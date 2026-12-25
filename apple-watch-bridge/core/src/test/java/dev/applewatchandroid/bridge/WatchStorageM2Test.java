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
import org.junit.Test;

public final class WatchStorageM2Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final String LOCAL_IDS_UUID = "44444444-5555-4666-8777-888888888888";
    private static final String PEER_IDS_UUID = "99999999-aaaa-4bbb-8ccc-dddddddddddd";
    private static final long WALL_MS = 1_791_253_000_000L;

    @Test
    public void nssReadOnlyGateAllowsEmptyUsageRequestAndStillRejectsPurgeRequest() {
        // Read-only gate allows empty USAGE_REQUEST (1), ABOUT_REQUEST (5), LOGS_REQUEST (24).
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.USAGE_REQUEST, new byte[0]);
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.ABOUT_REQUEST, new byte[0]);
        NanoSystemSettingsDiagnostics.requireReadOnlyRequest(NanoSystemSettingsDiagnostics.LOGS_REQUEST, new byte[0]);

        // Non-empty USAGE_REQUEST rejected.
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.USAGE_REQUEST, new byte[]{1}));

        // PURGE_USAGE_REQUEST (3) MUST remain strictly rejected by requireReadOnlyRequest.
        byte[] validPurge = WatchStorageCodec.encodePurgeBundleRequest("com.apple.NanoMusic");
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST, new byte[0]));
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST, validPurge));
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.USAGE_RESPONSE, new byte[0]));
        assertThrows(IllegalArgumentException.class, () ->
                NanoSystemSettingsDiagnostics.requireReadOnlyRequest(
                        NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE, new byte[0]));
    }

    @Test
    public void idsSenderRoutesUsageAndValidatedPurgeAndDoesNotConsumeSequenceOnInvalidPurge() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        try (IdsModernSessionCoordinator phone = new IdsModernSessionCoordinator(
                random, 100L, localD, remoteD, localC, remoteC, LOCAL_IDS_UUID, true);
             IdsModernSessionCoordinator watch = new IdsModernSessionCoordinator(
                     random, 200L, remoteD, localD, remoteC, localC, PEER_IDS_UUID, true)) {
            pump(phone, watch, phone.startControl());
            pump(phone, watch, phone.startInitialLane(NanoRegistryPropertyCodec.CLASS_D_SERVICE));

            // 3-arg sendApplicationProtobuf allows empty NSS USAGE_REQUEST (1) with ExpectsPeerResponse + WantsAppAck.
            List<IdsModernSessionCoordinator.SessionEvent> usageEvents;
            try (var sent = phone.sendApplicationProtobuf(
                    NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.USAGE_REQUEST, new byte[0])) {
                usageEvents = pump(phone, watch, sent);
            }
            IdsModernSessionCoordinator.SessionEvent watchUsage = findWatchProtobuf(
                    usageEvents, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.USAGE_REQUEST);
            assertNotNull("Watch must receive NSS USAGE_REQUEST (1)", watchUsage);
            assertFalse(watchUsage.response);
            assertEquals(0, watchUsage.payloadLength());
            assertEquals(
                    IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    watchUsage.flags & (IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE
                            | IdsSocketPairCodec.FLAG_WANTS_APP_ACK));

            // 3-arg sendApplicationProtobuf MUST reject PURGE_USAGE_REQUEST (3).
            byte[] validPurge = WatchStorageCodec.encodePurgeBundleRequest("com.apple.NanoMusic");
            assertThrows(IllegalArgumentException.class, () ->
                    phone.sendApplicationProtobuf(
                            NanoSystemSettingsDiagnostics.TOPIC,
                            NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST,
                            validPurge));

            // Invalid purge payload MUST fail BEFORE consuming an IDS message sequence number!
            long seqBeforeReject = phone.applicationMessages.snapshot().nextSequence;
            assertThrows(IllegalArgumentException.class, () -> phone.sendWatchStoragePurge(new byte[0]));
            assertThrows(IllegalArgumentException.class, () -> phone.sendWatchStoragePurge(
                    BridgeTestProto.message(
                            BridgeTestProto.fieldString(1, "com.apple.NanoMusic"),
                            BridgeTestProto.fieldVarint(2, 1L))));
            assertEquals("Rejected purge payload must not consume an IDS sequence number",
                    seqBeforeReject, phone.applicationMessages.snapshot().nextSequence);

            // Valid dedicated sendWatchStoragePurge sends type 3 with ExpectsPeerResponse + WantsAppAck.
            List<IdsModernSessionCoordinator.SessionEvent> purgeEvents;
            try (var sent = phone.sendWatchStoragePurge(validPurge)) {
                purgeEvents = pump(phone, watch, sent);
            }
            IdsModernSessionCoordinator.SessionEvent watchPurge = findWatchProtobuf(
                    purgeEvents, NanoSystemSettingsDiagnostics.TOPIC, NanoSystemSettingsDiagnostics.PURGE_USAGE_REQUEST);
            assertNotNull("Watch must receive NSS PURGE_USAGE_REQUEST (3)", watchPurge);
            assertFalse(watchPurge.response);
            assertEquals(
                    IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE | IdsSocketPairCodec.FLAG_WANTS_APP_ACK,
                    watchPurge.flags & (IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE
                            | IdsSocketPairCodec.FLAG_WANTS_APP_ACK));
            byte[] receivedPayload = watchPurge.payload();
            try {
                assertEquals("com.apple.NanoMusic", WatchStorageCodec.decodePurgeBundleRequest(receivedPayload));
            } finally {
                Arrays.fill(receivedPayload, (byte) 0);
            }
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
        }
    }

    @Test
    public void usageResponseDecodesModernTagsLegacyFallbackOverflowClampingAndStrictManualPurgeGating() {
        // Build modern NSSUsageRespMsg with tags 1..6, 8..21, 23..28, duplicate bundleId merge,
        // overflow uint64 clamping, and an app with purgeableBytes > 0 but supportsManualPurge=false.
        byte[] musicSize1 = BridgeTestProto.message(
                BridgeTestProto.fieldVarint(1, 5_000_000L),
                BridgeTestProto.fieldVarint(2, 100_000_000L),
                BridgeTestProto.fieldVarint(3, 50_000_000L));
        byte[] musicSize2 = BridgeTestProto.message(
                BridgeTestProto.fieldVarint(1, 1_000_000L),
                BridgeTestProto.fieldVarint(2, 20_000_000L),
                BridgeTestProto.fieldVarint(3, 10_000_000L));
        byte[] musicBundle1 = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "  Music\u0085  "),
                BridgeTestProto.fieldString(2, "com.apple.NanoMusic"),
                BridgeTestProto.fieldString(3, "1.0"),
                BridgeTestProto.fieldString(4, "Apple Inc."),
                BridgeTestProto.fieldVarint(5, 0L),
                BridgeTestProto.fieldBytes(6, musicSize1));
        byte[] musicBundle2 = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Ignored Second Name"),
                BridgeTestProto.fieldString(2, "com.apple.NanoMusic"),
                BridgeTestProto.fieldVarint(5, 1L), // OR-ed true on dedupe!
                BridgeTestProto.fieldBytes(6, musicSize2));

        // App with huge purgeableBytes > 0 and explicit supportsManualPurge=false MUST NOT become purgeable!
        byte[] nonPurgeableApp = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Photos"),
                BridgeTestProto.fieldString(2, "com.apple.NanoPhotos"),
                BridgeTestProto.fieldVarint(5, 0L),
                BridgeTestProto.fieldBytes(6, BridgeTestProto.message(
                        BridgeTestProto.fieldVarint(1, 2_000_000L),
                        BridgeTestProto.fieldVarint(2, 10_000_000L),
                        BridgeTestProto.fieldVarint(3, 500_000_000L))));

        // Overflow unsigned uint64 (>= 2^63) MUST clamp to MAX_SAFE_JSON_INT (2^53), never become negative/0.
        byte[] overflowApp = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "OverflowApp"),
                BridgeTestProto.fieldString(2, "com.example.overflow"),
                BridgeTestProto.fieldBytes(6, BridgeTestProto.message(
                        BridgeTestProto.fieldVarint(1, -1L), // 0xFFFF_FFFF_FFFF_FFFF uint64
                        BridgeTestProto.fieldVarint(2, WatchStorageCodec.MAX_SAFE_JSON_INT + 999L),
                        BridgeTestProto.fieldVarint(3, 123L))));

        byte[] catApps = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Apps"),
                BridgeTestProto.fieldString(2, "CAT_APPS"),
                BridgeTestProto.fieldBytes(3, BridgeTestProto.message(
                        BridgeTestProto.fieldVarint(1, 1000L),
                        BridgeTestProto.fieldVarint(2, 2000L),
                        BridgeTestProto.fieldVarint(3, 3000L))));
        byte[] catAppsDup = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Apps Dup"),
                BridgeTestProto.fieldString(2, "CAT_APPS"),
                BridgeTestProto.fieldBytes(3, BridgeTestProto.message(
                        BridgeTestProto.fieldVarint(1, 500L),
                        BridgeTestProto.fieldVarint(2, 100L),
                        BridgeTestProto.fieldVarint(3, 50L))));
        byte[] catPhotos = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Photos"),
                BridgeTestProto.fieldString(2, "CAT_PHOTOS"),
                BridgeTestProto.fieldBytes(3, BridgeTestProto.message(
                        BridgeTestProto.fieldVarint(1, 0L),
                        BridgeTestProto.fieldVarint(2, 99_000L),
                        BridgeTestProto.fieldVarint(3, 0L))));

        byte[] modernPayload = BridgeTestProto.message(
                BridgeTestProto.fieldVarint(1, 12_884_901_888L),
                BridgeTestProto.fieldVarint(2, 21_474_836_480L),
                BridgeTestProto.fieldFixed32(3, Float.floatToRawIntBits(14_400.0f)),
                BridgeTestProto.fieldFixed32(4, Float.floatToRawIntBits(Float.NaN)), // NaN -> omitted (null)
                BridgeTestProto.fieldVarint(5, 1L),
                BridgeTestProto.fieldVarint(6, 0L),
                BridgeTestProto.fieldVarint(8, 100L),
                BridgeTestProto.fieldVarint(21, 200L),
                BridgeTestProto.fieldString(23, "com.apple.NanoMusic"),
                BridgeTestProto.fieldBytes(26, musicBundle1),
                BridgeTestProto.fieldBytes(26, musicBundle2),
                BridgeTestProto.fieldBytes(26, nonPurgeableApp),
                BridgeTestProto.fieldBytes(26, overflowApp),
                BridgeTestProto.fieldBytes(27, catApps),
                BridgeTestProto.fieldBytes(27, catAppsDup),
                BridgeTestProto.fieldBytes(27, catPhotos),
                BridgeTestProto.fieldVarint(28, 34_359_738_368L),
                BridgeTestProto.fieldVarint(99, 777L)); // unknown future tag skipped

        WatchStorageCodec.UsageResponse modern = WatchStorageCodec.decodeUsageResponse(modernPayload);
        assertEquals(34_359_738_368L, modern.capacityBytes());
        assertEquals(12_884_901_888L, modern.usedBytes());
        assertEquals(21_474_836_480L, modern.availableBytes());
        assertEquals(Long.valueOf(14_400L), modern.usageTimeSeconds());
        assertNull("Non-finite standbyTimeSeconds must be omitted", modern.standbyTimeSeconds());
        assertTrue(modern.trusted());
        assertFalse(modern.partiallyCharged());

        // Categories deduped & summed in order.
        assertEquals(2, modern.categories().size());
        assertEquals("CAT_APPS", modern.categories().get(0).id());
        assertEquals("Apps", modern.categories().get(0).name());
        assertEquals(1500L, modern.categories().get(0).fixedBytes());
        assertEquals(2100L, modern.categories().get(0).docsAndDataBytes());
        assertEquals(3050L, modern.categories().get(0).purgeableBytes());
        assertEquals("CAT_PHOTOS", modern.categories().get(1).id());

        // Apps sorted descending by totalBytes: overflowApp > Photos (512M) > Music (186M).
        assertEquals(3, modern.apps().size());
        WatchStorageCodec.AppUsageEntry first = modern.apps().get(0);
        assertEquals("com.example.overflow", first.bundleId());
        assertEquals(WatchStorageCodec.MAX_SAFE_JSON_INT, first.fixedBytes());
        assertEquals(WatchStorageCodec.MAX_SAFE_JSON_INT, first.docsAndDataBytes());
        assertEquals(123L, first.purgeableBytes());
        assertFalse("NEVER infer supportsManualPurge from purgeableBytes > 0", first.supportsManualPurge());
        assertFalse(first.canPurge());

        WatchStorageCodec.AppUsageEntry second = modern.apps().get(1);
        assertEquals("com.apple.NanoPhotos", second.bundleId());
        assertEquals(500_000_000L, second.purgeableBytes());
        assertFalse("Explicit supportsManualPurge=false must block canPurge even with 500MB purgeable",
                second.supportsManualPurge());
        assertFalse(second.canPurge());

        WatchStorageCodec.AppUsageEntry third = modern.apps().get(2);
        assertEquals("com.apple.NanoMusic", third.bundleId());
        assertEquals("Music", third.name());
        assertEquals("1.0", third.bundleVersion());
        assertEquals("Apple Inc.", third.vendor());
        assertEquals(6_000_000L, third.fixedBytes());
        assertEquals(120_000_000L, third.docsAndDataBytes());
        assertEquals(60_000_000L, third.purgeableBytes());
        assertTrue(third.supportsManualPurge());
        assertTrue(third.canPurge());

        // Legacy fallback (tag 22 + tag 7, no tag 26, no tag 28 -> capacity = satAdd(used, available)).
        byte[] legacyBundle = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Podcasts"),
                BridgeTestProto.fieldString(2, "com.apple.podcasts"),
                BridgeTestProto.fieldBytes(3, BridgeTestProto.message(
                        BridgeTestProto.fieldString(1, "Episodes"),
                        BridgeTestProto.fieldVarint(2, 40_000_000L))),
                BridgeTestProto.fieldBytes(3, BridgeTestProto.message(
                        BridgeTestProto.fieldString(1, "Artwork"),
                        BridgeTestProto.fieldVarint(2, 5_000_000L))),
                BridgeTestProto.fieldVarint(4, 1L)); // legacy tag 4 purgeable=true
        byte[] legacyApp = BridgeTestProto.message(
                BridgeTestProto.fieldString(1, "Timer"),
                BridgeTestProto.fieldString(2, "com.apple.NanoTimer"),
                BridgeTestProto.fieldString(3, "2.0"),
                BridgeTestProto.fieldVarint(4, 1_000_000L),
                BridgeTestProto.fieldVarint(5, 2_000_000L),
                BridgeTestProto.fieldVarint(6, 500_000L));
        byte[] legacyPayload = BridgeTestProto.message(
                BridgeTestProto.fieldVarint(1, 5_000_000_000L),
                BridgeTestProto.fieldVarint(2, 10_000_000_000L),
                BridgeTestProto.fieldFixed32(3, Float.floatToRawIntBits(-10.0f)), // negative -> omitted
                BridgeTestProto.fieldFixed32(4, Float.floatToRawIntBits(7_200.4f)),
                BridgeTestProto.fieldBytes(22, legacyBundle),
                BridgeTestProto.fieldBytes(7, legacyApp));
        WatchStorageCodec.UsageResponse legacy = WatchStorageCodec.decodeUsageResponse(legacyPayload);
        assertEquals(15_000_000_000L, legacy.capacityBytes());
        assertNull(legacy.usageTimeSeconds());
        assertEquals(Long.valueOf(7_200L), legacy.standbyTimeSeconds());
        assertEquals(2, legacy.apps().size());
        assertEquals("com.apple.podcasts", legacy.apps().get(0).bundleId());
        assertEquals(45_000_000L, legacy.apps().get(0).docsAndDataBytes());
        assertTrue(legacy.apps().get(0).supportsManualPurge());
        assertEquals("com.apple.NanoTimer", legacy.apps().get(1).bundleId());
        assertEquals(1_000_000L, legacy.apps().get(1).fixedBytes());
        assertEquals(2_500_000L, legacy.apps().get(1).docsAndDataBytes());
        assertFalse(legacy.apps().get(1).supportsManualPurge());
    }

    @Test
    public void purgeRequestAndResponseDecodeSuccessArchivedNsErrorAndFallbacks() {
        byte[] req = WatchStorageCodec.encodePurgeBundleRequest("com.apple.NanoMusic");
        assertEquals("com.apple.NanoMusic", WatchStorageCodec.decodePurgeBundleRequest(req));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodePurgeBundleRequest(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodePurgeBundleRequest(
                BridgeTestProto.message(
                        BridgeTestProto.fieldString(1, "com.apple.NanoMusic"),
                        BridgeTestProto.fieldString(1, "com.apple.NanoMusic"))));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodePurgeBundleRequest(
                BridgeTestProto.fieldString(1, "../evil")));

        // Empty 0-byte payload or absent tag 1 -> success.
        assertTrue(WatchStorageCodec.decodePurgeBundleResponse(new byte[0]).succeeded());
        assertTrue(WatchStorageCodec.decodePurgeBundleResponse(BridgeTestProto.fieldVarint(9, 1L)).succeeded());

        // Present tag 1 with valid NSKeyedArchiver NSError -> extracted domain & code.
        byte[] archivedErr = encodeArchivedNsError("com.apple.NanoSystemSettings.Error", -42L, "NSError", List.of("NSError", "NSObject"));
        WatchStorageCodec.PurgeBundleResponse errResp =
                WatchStorageCodec.decodePurgeBundleResponse(BridgeTestProto.fieldBytes(1, archivedErr));
        assertFalse(errResp.succeeded());
        assertEquals("com.apple.NanoSystemSettings.Error", errResp.errorDomain());
        assertEquals(-42L, errResp.errorCode());

        // Subclass of NSError with extreme Long.MIN_VALUE clamps cleanly to -MAX_SAFE_JSON_INT.
        byte[] subclassErr = encodeArchivedNsError("NSCocoaErrorDomain", Long.MIN_VALUE, "NSSCustomError", List.of("NSSCustomError", "NSError", "NSObject"));
        WatchStorageCodec.PurgeBundleResponse clampedResp =
                WatchStorageCodec.decodePurgeBundleResponse(BridgeTestProto.fieldBytes(1, subclassErr));
        assertFalse(clampedResp.succeeded());
        assertEquals("NSCocoaErrorDomain", clampedResp.errorDomain());
        assertEquals(-WatchStorageCodec.MAX_SAFE_JSON_INT, clampedResp.errorCode());

        // Present tag 1 with empty bytes, non-bplist garbage, or non-NSError $class -> failed with fallback ("NSSErrorDomain", 2L).
        byte[] nonErrorArchive = encodeArchivedNsError("FakeDomain", 99L, "NSDictionary", List.of("NSDictionary", "NSObject"));
        for (byte[] fallbackCase : new byte[][]{
                BridgeTestProto.fieldBytes(1, new byte[0]),
                BridgeTestProto.fieldBytes(1, "not-a-bplist".getBytes(StandardCharsets.UTF_8)),
                BridgeTestProto.fieldBytes(1, nonErrorArchive)
        }) {
            WatchStorageCodec.PurgeBundleResponse resp = WatchStorageCodec.decodePurgeBundleResponse(fallbackCase);
            assertFalse("Present tag 1 must always indicate failure", resp.succeeded());
            assertEquals("NSSErrorDomain", resp.errorDomain());
            assertEquals(2L, resp.errorCode());
        }

        // Oversized tag 1 (> 32 KiB) throws.
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodePurgeBundleResponse(
                BridgeTestProto.fieldBytes(1, new byte[WatchStorageCodec.MAX_PURGE_ERROR_BYTES + 1])));
    }

    @Test
    public void jsonCodecEnforcesInvariantsRedactionAndWorstCase256KiBBudgetShedding() {
        WatchStorageCodec.AppUsageEntry purgeable = new WatchStorageCodec.AppUsageEntry(
                "com.apple.NanoMusic", "Music", "1.0", "Apple Inc.",
                5_000_000L, 100_000_000L, 50_000_000L, true, true);
        WatchStorageCodec.CategoryEntry cat = new WatchStorageCodec.CategoryEntry(
                "CAT_APPS", "Apps", 5_000_000L, 100_000_000L, 50_000_000L);
        WatchStorageCodec.PurgeError err = new WatchStorageCodec.PurgeError(
                "com.apple.NanoMusic", 2L, "NSSErrorDomain");
        WatchStorageCodec.Snapshot snap = new WatchStorageCodec.Snapshot(
                1, PAIR, EPOCH, 3L, WALL_MS, 32_000_000_000L, 12_000_000_000L, 20_000_000_000L,
                14_400L, 43_200L, true, false, List.of(cat), List.of(purgeable), err);

        // Redacted toString() never exposes names, vendors, or bundleIds.
        assertFalse(purgeable.toString().contains("Music"));
        assertFalse(purgeable.toString().contains("com.apple.NanoMusic"));
        assertFalse(cat.toString().contains("CAT_APPS"));
        assertFalse(err.toString().contains("com.apple.NanoMusic"));
        assertFalse(snap.toString().contains("Music"));

        String json = WatchStorageCodec.encodeJson(snap);
        assertEquals(snap, WatchStorageCodec.decodeJson(json));
        assertTrue(snap.canPurge("com.apple.NanoMusic"));

        // Offline read-only strips canPurge while keeping supportsManualPurge and round-tripping cleanly.
        WatchStorageCodec.Snapshot offline = snap.asOfflineReadOnly();
        assertFalse(offline.canPurge("com.apple.NanoMusic"));
        assertTrue(offline.apps().get(0).supportsManualPurge());
        assertFalse(offline.apps().get(0).canPurge());
        assertEquals(offline, WatchStorageCodec.decodeUtf8(WatchStorageCodec.encodeUtf8(offline)));

        // Fail-closed invariants:
        assertThrows(IllegalArgumentException.class, () -> new WatchStorageCodec.AppUsageEntry(
                "com.example.bad", "Bad", null, null, 0L, 0L, 100L, false, true));
        assertThrows(IllegalArgumentException.class, () -> new WatchStorageCodec.Snapshot(
                1, PAIR, EPOCH, 1L, WatchStorageCodec.MAX_EPOCH_MS + 1L,
                10L, 5L, 5L, null, null, true, false, List.of(), List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new WatchStorageCodec.Snapshot(
                1, PAIR, EPOCH, 1L, WALL_MS, 10L, 5L, 5L, null, null, true, false,
                List.of(cat, cat), List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new WatchStorageCodec.Snapshot(
                1, PAIR, EPOCH, 1L, WALL_MS, 10L, 5L, 5L, null, null, true, false,
                List.of(), List.of(purgeable, purgeable), null));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodeJson(
                json.replace("\"CAT_APPS\"", "\" CAT_APPS \"")));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodeJson(
                json.replace("\"CAT_APPS\"", "\"CAT\\u0085APPS\"")));
        assertThrows(IllegalArgumentException.class, () -> WatchStorageCodec.decodeJson(
                json.replace("\"CAT_APPS\"", "\"" + "C".repeat(129) + "\"")));

        // Worst-case 512 CJK apps (255-char bundleIds, 160-char CJK names, 128-char CJK vendor, 64-char version)
        // + 32 categories with 128-char CJK ids + asOfflineReadOnly() MUST fit <= 256 KiB and round-trip!
        String cjkName = "時計ストレージ管理".repeat(20); // 160 CJK chars (480 UTF-8 bytes)
        String cjkVendor = "製造元会社".repeat(25); // 125 CJK chars
        String cjkVer = "版本".repeat(32); // 64 CJK chars
        String pad240 = "a".repeat(240);
        List<WatchStorageCodec.AppUsageEntry> worstApps = new ArrayList<>(WatchStorageCodec.MAX_APPS);
        for (int i = 0; i < WatchStorageCodec.MAX_APPS; i++) {
            worstApps.add(new WatchStorageCodec.AppUsageEntry(
                    String.format("c.%s.%04d", pad240, i),
                    cjkName,
                    cjkVer,
                    cjkVendor,
                    WatchStorageCodec.MAX_SAFE_JSON_INT,
                    WatchStorageCodec.MAX_SAFE_JSON_INT,
                    WatchStorageCodec.MAX_SAFE_JSON_INT,
                    true,
                    true));
        }
        String cjkCatPad = "分類".repeat(60); // 120 CJK chars
        List<WatchStorageCodec.CategoryEntry> worstCats = new ArrayList<>(WatchStorageCodec.MAX_CATEGORIES);
        for (int i = 0; i < WatchStorageCodec.MAX_CATEGORIES; i++) {
            worstCats.add(new WatchStorageCodec.CategoryEntry(
                    cjkCatPad + String.format("%04d", i),
                    cjkName,
                    WatchStorageCodec.MAX_SAFE_JSON_INT,
                    WatchStorageCodec.MAX_SAFE_JSON_INT,
                    WatchStorageCodec.MAX_SAFE_JSON_INT));
        }
        WatchStorageCodec.Snapshot worstCase = new WatchStorageCodec.Snapshot(
                1, PAIR, EPOCH, 55L, WALL_MS,
                WatchStorageCodec.MAX_SAFE_JSON_INT,
                WatchStorageCodec.MAX_SAFE_JSON_INT,
                WatchStorageCodec.MAX_SAFE_JSON_INT,
                WatchStorageCodec.MAX_SAFE_JSON_INT,
                WatchStorageCodec.MAX_SAFE_JSON_INT,
                true, true, worstCats, worstApps,
                new WatchStorageCodec.PurgeError(String.format("c.%s.%04d", pad240, 0), 2L, "NSSErrorDomain"));

        byte[] liveUtf8 = WatchStorageCodec.encodeUtf8(worstCase);
        assertTrue("Worst-case live storage JSON must fit <= 256 KiB, was " + liveUtf8.length,
                liveUtf8.length <= WatchStorageCodec.MAX_JSON_BYTES);
        WatchStorageCodec.Snapshot decodedLive = WatchStorageCodec.decodeUtf8(liveUtf8);
        assertEquals(WatchStorageCodec.MAX_APPS, decodedLive.apps().size());
        assertEquals(WatchStorageCodec.MAX_CATEGORIES, decodedLive.categories().size());
        assertNull("Vendor should have been shed in Stage 1+", decodedLive.apps().get(0).vendor());
        assertNull("bundleVersion should have been shed in Stage 1+", decodedLive.apps().get(0).bundleVersion());

        // Direct Stage-2 truncation edge cases: non-ASCII CJK category.id cannot fit 1 byte -> "-" fallback;
        // surrogate-pair emoji never splits mid-surrogate!
        assertEquals("-", WatchStorageCodec.truncateNameForJsonBytes("分類名", "分類ID", 1));
        assertEquals("C", WatchStorageCodec.truncateNameForJsonBytes("分類名", "CAT_APPS", 1));
        assertEquals("😀", WatchStorageCodec.truncateNameForJsonBytes("😀😀", "CAT_EMOJI", 4));
        assertEquals("CAT", WatchStorageCodec.truncateNameForJsonBytes("😀😀", "CAT_EMOJI", 3));
        assertEquals("-", WatchStorageCodec.truncateNameForJsonBytes("😀😀", "😀ID", 3));

        byte[] offlineUtf8 = WatchStorageCodec.encodeUtf8(worstCase.asOfflineReadOnly());
        assertTrue("Worst-case offline storage JSON must fit <= 256 KiB, was " + offlineUtf8.length,
                offlineUtf8.length <= WatchStorageCodec.MAX_JSON_BYTES);
        WatchStorageCodec.Snapshot decodedOffline = WatchStorageCodec.decodeUtf8(offlineUtf8);
        assertEquals(WatchStorageCodec.MAX_APPS, decodedOffline.apps().size());
        assertFalse(decodedOffline.canPurge(decodedOffline.apps().get(0).bundleId()));
    }

    @Test
    public void storageStoreSavesLoadsRejectsForeignPairAndClearsSafely() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-storage-store-");
        try {
            WatchStorageStore.clearAll(null);
            assertNull(WatchStorageStore.load(null, PAIR));
            assertNull(WatchStorageStore.load(tempDir, PAIR));

            WatchStorageCodec.Snapshot snap = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 4L, WALL_MS, 32_000_000_000L, 10_000_000_000L, 22_000_000_000L,
                    null, null, true, false,
                    List.of(new WatchStorageCodec.CategoryEntry("CAT_APPS", "Apps", 100L, 200L, 50L)),
                    List.of(new WatchStorageCodec.AppUsageEntry(
                            "com.apple.NanoMusic", "Music", "1.0", "Apple Inc.",
                            100L, 200L, 50L, true, true)),
                    null);
            WatchStorageStore.save(tempDir, snap);
            assertEquals(snap, WatchStorageStore.load(tempDir, PAIR));
            assertNull(WatchStorageStore.load(tempDir, UUID.randomUUID()));

            WatchStorageStore.clearAll(tempDir);
            assertNull(WatchStorageStore.load(tempDir, PAIR));
        } finally {
            WatchStorageStore.clearAll(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void storageSessionSeparatesClocksCoalescesRefreshesAndEnforcesPurgeStateMachine() {
        WatchStorageSession session = new WatchStorageSession(PAIR, EPOCH);
        UUID req1 = UUID.randomUUID();
        UUID req2 = UUID.randomUUID();

        // Fail-closed before any live usage snapshot.
        assertThrows(IllegalArgumentException.class, () -> session.preparePurge("com.apple.NanoMusic", 1_000L));

        // prepareRefresh is non-mutating when shouldSend==true.
        assertTrue(session.prepareRefresh(req1, 1_000L).shouldSend());
        assertTrue(session.prepareRefresh(req1, 1_001L).shouldSend());

        // Register sent USAGE_REQUEST; second refresh coalesces onto it, and null waiter never inserts null.
        String usageUuid = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(WatchStorageSession.Kind.USAGE_REQUEST, usageUuid, req1, null, 1_000L);
        WatchStorageSession.RefreshPlan coalesced = session.prepareRefresh(req2, 1_500L);
        assertFalse(coalesced.shouldSend());
        assertEquals(usageUuid, coalesced.coalescedMessageUuid());
        assertFalse(session.prepareRefresh(null, 1_600L).shouldSend());

        // Unsolicited / wrong UUID ignored.
        WatchStorageSession.ReceiveResult unsolicited = session.receiveUsageResponse(
                new byte[0], UUID.randomUUID().toString(), 2_000L, WALL_MS);
        assertFalse(unsolicited.snapshotChanged());
        assertTrue(unsolicited.completedRequests().isEmpty());

        // Deliver correlated USAGE_RESPONSE even if wall clock jumped backwards; TTL uses monotonic elapsedMs (150s < 180s).
        byte[] usagePayload = BridgeTestProto.message(
                BridgeTestProto.fieldVarint(1, 5_000L),
                BridgeTestProto.fieldVarint(2, 15_000L),
                BridgeTestProto.fieldBytes(26, BridgeTestProto.message(
                        BridgeTestProto.fieldString(1, "Music"),
                        BridgeTestProto.fieldString(2, "com.apple.NanoMusic"),
                        BridgeTestProto.fieldVarint(5, 1L),
                        BridgeTestProto.fieldBytes(6, BridgeTestProto.message(
                                BridgeTestProto.fieldVarint(1, 1_000L),
                                BridgeTestProto.fieldVarint(2, 2_000L),
                                BridgeTestProto.fieldVarint(3, 500L))))),
                BridgeTestProto.fieldBytes(26, BridgeTestProto.message(
                        BridgeTestProto.fieldString(1, "Mail"),
                        BridgeTestProto.fieldString(2, "com.apple.NanoMail"),
                        BridgeTestProto.fieldVarint(5, 0L),
                        BridgeTestProto.fieldBytes(6, BridgeTestProto.message(
                                BridgeTestProto.fieldVarint(1, 1_000L),
                                BridgeTestProto.fieldVarint(2, 2_000L),
                                BridgeTestProto.fieldVarint(3, 500L))))));
        WatchStorageSession.ReceiveResult usageRes =
                session.receiveUsageResponse(usagePayload, usageUuid, 151_000L, WALL_MS);
        assertTrue(usageRes.snapshotChanged());
        assertFalse(usageRes.followUpRefresh());
        assertEquals(2, usageRes.completedRequests().size());
        assertTrue(usageRes.completedRequests().contains(new WatchStorageSession.CompletedRequest(req1, true)));
        assertTrue(usageRes.completedRequests().contains(new WatchStorageSession.CompletedRequest(req2, true)));
        assertEquals(1L, session.snapshot().revision());
        assertEquals(WALL_MS, session.snapshot().observedAt());

        // Non-purgeable app fails closed.
        assertThrows(IllegalArgumentException.class, () -> session.preparePurge("com.apple.NanoMail", 152_000L));

        // Purge success when lastPurgeError == null: snapshotChanged == false, revision unchanged, followUpRefresh == true!
        UUID purgeReq1 = UUID.randomUUID();
        byte[] purgePayload1 = session.preparePurge("com.apple.NanoMusic", 152_000L);
        assertEquals("com.apple.NanoMusic", WatchStorageCodec.decodePurgeBundleRequest(purgePayload1));
        String purgeUuid1 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(WatchStorageSession.Kind.PURGE_BUNDLE, purgeUuid1, purgeReq1, "com.apple.NanoMusic", 152_000L);
        // Concurrent purge for same bundleId rejected while in flight.
        assertThrows(IllegalArgumentException.class, () -> session.preparePurge("com.apple.NanoMusic", 152_500L));
        WatchStorageSession.ReceiveResult purgeOkNoPriorErr =
                session.receivePurgeResponse(new byte[0], purgeUuid1, 153_000L, WALL_MS + 1_000L);
        assertFalse("Success without prior error must not synthesize snapshotChanged", purgeOkNoPriorErr.snapshotChanged());
        assertTrue(purgeOkNoPriorErr.followUpRefresh());
        assertEquals(List.of(new WatchStorageSession.CompletedRequest(purgeReq1, true)),
                purgeOkNoPriorErr.completedRequests());
        assertEquals(1L, session.snapshot().revision());

        // Purge error sets lastPurgeError, bumps revision, snapshotChanged == true, followUpRefresh == false.
        UUID purgeReq2 = UUID.randomUUID();
        session.preparePurge("com.apple.NanoMusic", 154_000L);
        String purgeUuid2 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(WatchStorageSession.Kind.PURGE_BUNDLE, purgeUuid2, purgeReq2, "com.apple.NanoMusic", 154_000L);
        byte[] errProto = BridgeTestProto.fieldBytes(1,
                encodeArchivedNsError("NSSErrorDomain", 7L, "NSError", List.of("NSError")));
        WatchStorageSession.ReceiveResult purgeFail =
                session.receivePurgeResponse(errProto, purgeUuid2, 155_000L, WALL_MS + 2_000L);
        assertTrue(purgeFail.snapshotChanged());
        assertFalse(purgeFail.followUpRefresh());
        assertEquals(List.of(new WatchStorageSession.CompletedRequest(purgeReq2, false)),
                purgeFail.completedRequests());
        assertEquals(2L, session.snapshot().revision());
        assertNotNull(session.snapshot().lastPurgeError());
        assertEquals(7L, session.snapshot().lastPurgeError().code());

        // Purge success AFTER prior error clears lastPurgeError, bumps revision, snapshotChanged == true, followUpRefresh == true!
        UUID purgeReq3 = UUID.randomUUID();
        session.preparePurge("com.apple.NanoMusic", 156_000L);
        String purgeUuid3 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(WatchStorageSession.Kind.PURGE_BUNDLE, purgeUuid3, purgeReq3, "com.apple.NanoMusic", 156_000L);
        WatchStorageSession.ReceiveResult purgeOkClearsErr =
                session.receivePurgeResponse(new byte[0], purgeUuid3, 157_000L, WALL_MS - 50_000L);
        assertTrue("Clearing prior lastPurgeError must emit snapshotChanged", purgeOkClearsErr.snapshotChanged());
        assertTrue(purgeOkClearsErr.followUpRefresh());
        assertEquals(3L, session.snapshot().revision());
        assertNull(session.snapshot().lastPurgeError());
        assertEquals("observedAt must stay monotonic despite NTP backwards jump",
                WALL_MS + 2_000L, session.snapshot().observedAt());

        // Monotonic TTL expiry (>= 180s): pending request expires cleanly.
        String expiringUuid = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(WatchStorageSession.Kind.USAGE_REQUEST, expiringUuid, UUID.randomUUID(), null, 200_000L);
        assertTrue("Expired pending RPC must allow fresh refresh",
                session.prepareRefresh(UUID.randomUUID(), 380_000L).shouldSend());
    }

    @Test
    public void commandPolicyTrackerIsolationAndDispatcherLifecycleWorkAsSpecified() {
        assertTrue(OperationalCommandPolicy.isAllowed("REQUEST_WATCH_STORAGE"));
        assertTrue(OperationalCommandPolicy.isAllowed("PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic"));
        assertFalse(OperationalCommandPolicy.isAllowed("PURGE_WATCH_STORAGE_CACHE:"));
        assertFalse(OperationalCommandPolicy.isAllowed("PURGE_WATCH_STORAGE_CACHE:../bad"));
        assertFalse(OperationalCommandPolicy.isAllowed("PURGE_WATCH_STORAGE_CACHE:com.app\nSTOP"));

        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(16, statuses::add);
        UUID epoch = tracker.newEpoch();

        UUID aboutId = UUID.randomUUID();
        BridgeCommandCodec.Request aboutReq = new BridgeCommandCodec.Request(
                aboutId, epoch, 60_000L, "REQUEST_DEVICE_ABOUT");
        assertTrue(tracker.accept(aboutReq, 1_000L, () -> true));
        tracker.idsQueued(aboutReq, NanoSystemSettingsDiagnostics.TOPIC, "ABOUT-UUID",
                NanoSystemSettingsDiagnostics.ABOUT_RESPONSE);

        UUID usageId = UUID.randomUUID();
        BridgeCommandCodec.Request usageReq = new BridgeCommandCodec.Request(
                usageId, epoch, 60_000L, WatchStorageCodec.COMMAND_REFRESH);
        assertTrue(tracker.accept(usageReq, 1_000L, () -> true));
        tracker.idsQueued(usageReq, NanoSystemSettingsDiagnostics.TOPIC, "USAGE-UUID",
                NanoSystemSettingsDiagnostics.USAGE_RESPONSE);

        UUID purgeId = UUID.randomUUID();
        BridgeCommandCodec.Request purgeReq = new BridgeCommandCodec.Request(
                purgeId, epoch, 60_000L, "PURGE_WATCH_STORAGE_CACHE:com.apple.NanoMusic");
        assertTrue(tracker.accept(purgeReq, 1_000L, () -> true));
        tracker.idsQueued(purgeReq, NanoSystemSettingsDiagnostics.TOPIC, "PURGE-UUID",
                NanoSystemSettingsDiagnostics.PURGE_USAGE_RESPONSE);

        // completeNssStorageRequest MUST ignore null and MUST NOT touch ABOUT_RESPONSE entries!
        int countBefore = statuses.size();
        tracker.completeNssStorageRequest(null, true, 2_000L);
        tracker.completeNssStorageRequest(aboutId, false, 2_000L);
        assertEquals("completeNssStorageRequest must not affect ABOUT_RESPONSE or null requestId",
                countBefore, statuses.size());

        // Completes USAGE_RESPONSE -> APP_RESPONSE_RECEIVED and PURGE_USAGE_RESPONSE error -> FAILED.
        tracker.completeNssStorageRequest(usageId, true, 2_000L);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(statuses.size() - 1).stage());
        tracker.completeNssStorageRequest(purgeId, false, 2_000L);
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(statuses.size() - 1).stage());

        // BridgeIpcDispatcher storage observation, revision monotonicity, clear, and disconnect cleanup.
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] notifications = {0};
        BridgeIpcDispatcher.OnWatchStorageListener listener = () -> notifications[0]++;
        dispatcher.addWatchStorageListener(listener);
        try {
            dispatcher.updateConnectionState(true, "Apple Watch");
            WatchStorageCodec.Snapshot rev2 = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 2L, WALL_MS, 100L, 40L, 60L, null, null, true, false,
                    List.of(), List.of(), null);
            WatchStorageCodec.Snapshot rev1 = new WatchStorageCodec.Snapshot(
                    1, PAIR, EPOCH, 1L, WALL_MS, 100L, 30L, 70L, null, null, true, false,
                    List.of(), List.of(), null);
            dispatcher.observeWatchStorage(rev2);
            assertEquals(rev2, dispatcher.watchStorage(PAIR, EPOCH));
            assertEquals(1, notifications[0]);

            // Older revision for same (pair, epoch) is ignored.
            dispatcher.observeWatchStorage(rev1);
            assertEquals(rev2, dispatcher.watchStorage(PAIR, EPOCH));
            assertEquals(1, notifications[0]);

            dispatcher.clearWatchStorage();
            assertNull(dispatcher.watchStorage(PAIR, EPOCH));
            assertEquals(2, notifications[0]);

            dispatcher.observeWatchStorage(rev2);
            dispatcher.updateConnectionState(false, "Apple Watch");
            assertNull(dispatcher.watchStorage(PAIR, EPOCH));
        } finally {
            dispatcher.removeWatchStorageListener(listener);
            dispatcher.updateConnectionState(false, "Apple Watch");
        }
    }

    private static byte[] encodeArchivedNsError(String domain, long code, String className, List<String> classes) {
        Map<String, Object> classDict = new LinkedHashMap<>();
        classDict.put("$classname", className);
        classDict.put("$classes", classes);

        Map<String, Object> errDict = new LinkedHashMap<>();
        errDict.put("$class", new AppleBinaryPropertyList.Uid(3));
        errDict.put("NSDomain", new AppleBinaryPropertyList.Uid(2));
        errDict.put("NSCode", code);

        Map<String, Object> archive = new LinkedHashMap<>();
        archive.put("$archiver", "NSKeyedArchiver");
        archive.put("$version", 100_000L);
        archive.put("$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)));
        archive.put("$objects", List.of("$null", errDict, domain, classDict));
        return AppleBinaryPropertyList.encode(archive);
    }

    private static List<IdsModernSessionCoordinator.SessionEvent> pump(
            IdsModernSessionCoordinator phone,
            IdsModernSessionCoordinator watch,
            IdsModernSessionCoordinator.Output initial) {
        record Packet(boolean toWatch, OrdinaryIkeAuth.DataClass dataClass, byte[] bytes) {}
        List<IdsModernSessionCoordinator.SessionEvent> watchEvents = new ArrayList<>();
        ArrayDeque<Packet> queue = new ArrayDeque<>();
        try (initial) {
            for (IdsModernSessionCoordinator.RoutedPacket pkt : initial.packets()) {
                queue.addLast(new Packet(true, pkt.dataClass, pkt.clearIpv6Packet()));
            }
        }
        int steps = 0;
        while (!queue.isEmpty()) {
            if (++steps > 400) throw new AssertionError("IDS loopback did not converge");
            Packet pkt = queue.removeFirst();
            IdsModernSessionCoordinator receiver = pkt.toWatch ? watch : phone;
            try (IdsModernSessionCoordinator.Output out = receiver.accept(pkt.dataClass, pkt.bytes)) {
                if (pkt.toWatch) {
                    for (IdsModernSessionCoordinator.SessionEvent ev : out.events()) {
                        watchEvents.add(ev.copy());
                    }
                }
                for (IdsModernSessionCoordinator.RoutedPacket next : out.packets()) {
                    queue.addLast(new Packet(!pkt.toWatch, next.dataClass, next.clearIpv6Packet()));
                }
            } finally {
                Arrays.fill(pkt.bytes, (byte) 0);
            }
        }
        return watchEvents;
    }

    private static IdsModernSessionCoordinator.SessionEvent findWatchProtobuf(
            List<IdsModernSessionCoordinator.SessionEvent> events, String topic, int type) {
        for (IdsModernSessionCoordinator.SessionEvent ev : events) {
            if (ev.type == IdsModernSessionCoordinator.EventType.PROTOBUF_RECEIVED
                    && topic.equals(ev.topic)
                    && ev.protobufType == type) {
                return ev;
            }
        }
        return null;
    }
}
