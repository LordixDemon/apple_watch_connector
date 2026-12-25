package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class WatchAppsM1Test {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW_MS = 1_791_253_000_000L;

    @Test
    public void boundedJsonAndBinaryPlistSupportExplicitHigherObjectCapsAndKeepDefaults() {
        // Build a JSON array of 9,000 integers (> default 8192 nodes, < 32,768).
        StringBuilder json = new StringBuilder(48_000);
        json.append('[');
        for (int i = 0; i < 9_000; i++) {
            if (i > 0) json.append(',');
            json.append(i);
        }
        json.append(']');
        byte[] jsonBytes = json.toString().getBytes(StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BoundedJson.decode(jsonBytes, 256 * 1024));
        Object decodedJson = BoundedJson.decode(jsonBytes, 256 * 1024, 32_768);
        assertTrue(decodedJson instanceof List<?>);
        assertEquals(9_000, ((List<?>) decodedJson).size());
        assertThrows(IllegalArgumentException.class, () -> BoundedJson.decode(jsonBytes, 256 * 1024, 0));
        assertThrows(IllegalArgumentException.class, () -> BoundedJson.decode(jsonBytes, 256 * 1024, 65_537));

        // Build a valid binary plist with 9,000 distinct integer objects (> default 8192).
        byte[] bigPlist = buildLargeArrayBinaryPlist(9_000);
        assertThrows(IllegalArgumentException.class, () -> AppleBinaryPropertyList.decode(bigPlist));
        assertThrows(IllegalArgumentException.class,
                () -> AppleBinaryPropertyList.decodeBounded(bigPlist, 2 * 1024 * 1024));
        Object decodedPlist = AppleBinaryPropertyList.decodeBounded(bigPlist, 2 * 1024 * 1024, 32_768);
        assertTrue(decodedPlist instanceof List<?>);
        assertEquals(9_000, ((List<?>) decodedPlist).size());
        assertThrows(IllegalArgumentException.class,
                () -> AppleBinaryPropertyList.decodeBounded(bigPlist, 2 * 1024 * 1024, 0));
        assertThrows(IllegalArgumentException.class,
                () -> AppleBinaryPropertyList.decodeBounded(bigPlist, 2 * 1024 * 1024, 65_537));
    }

    @Test
    public void appSyncConduitCodecEncodesVerifiedWireShapesAndAbsoluteExpiry() {
        long wireExpiry = AppSyncConduitCodec.expiryForUnixMillis(NOW_MS, 120L);
        long expectedAppleSeconds = (NOW_MS / 1000L) - AppSyncConduitCodec.APPLE_EPOCH_OFFSET_SECONDS + 120L;
        assertEquals(expectedAppleSeconds, wireExpiry);
        assertTrue("Wire expiry must be absolute Apple Reference Date, not relative 120s", wireExpiry > 700_000_000L);
        assertEquals(
                (NOW_MS / 1000L) - AppSyncConduitCodec.APPLE_EPOCH_OFFSET_SECONDS + 3600L,
                AppSyncConduitCodec.expiryForUnixMillis(NOW_MS));

        String emptyDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);
        String weatherDbu = new WeatherCompanionCatalog(PAIR).databaseUuid();
        assertNotEquals(weatherDbu, emptyDbu);
        assertEquals(emptyDbu, AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR));

        Map<?, ?> reply28 = (Map<?, ?>) AppleBinaryPropertyList.decode(
                AppSyncConduitCodec.encodeEmptyCompanionCatalogReply(28, emptyDbu));
        assertEquals(29L, reply28.get("T"));
        assertEquals(emptyDbu, reply28.get("DBU"));
        assertEquals(0L, reply28.get("DBS"));
        assertEquals(List.of(), reply28.get("BL"));

        Map<?, ?> reply25 = (Map<?, ?>) AppleBinaryPropertyList.decode(
                AppSyncConduitCodec.encodeEmptyCompanionCatalogReply(25, emptyDbu));
        assertEquals(26L, reply25.get("T"));
        assertEquals(emptyDbu, reply25.get("DBU"));
        assertEquals(1L, reply25.get("DBS"));
        assertEquals(List.of(), reply25.get("AE"));

        Map<?, ?> reply23 = (Map<?, ?>) AppleBinaryPropertyList.decode(
                AppSyncConduitCodec.encodeEmptyCompanionCatalogReply(23, emptyDbu));
        assertEquals(24L, reply23.get("T"));
        assertEquals(emptyDbu, reply23.get("DBU"));
        assertEquals(0L, reply23.get("DBS"));
        assertEquals(List.of(), reply23.get("IL"));
        assertNull(AppSyncConduitCodec.encodeEmptyCompanionCatalogReply(27, emptyDbu));

        // T=3 uninstall MUST NOT carry UI key.
        Map<?, ?> t3 = (Map<?, ?>) AppleBinaryPropertyList.decode(
                AppSyncConduitCodec.encodeUninstall("com.example.watchapp"));
        assertEquals(Map.of("T", 3L, "BL", List.of("com.example.watchapp")), t3);
        assertFalse(t3.containsKey("UI"));

        // T=21 system app reinstall MUST carry exact 5 keys {T, BL, SD, DL, UI}.
        Map<?, ?> t21 = (Map<?, ?>) AppleBinaryPropertyList.decode(
                AppSyncConduitCodec.encodeInstallSystemApps(List.of("com.apple.NanoCalculator.watchkitapp")));
        assertEquals(5, t21.size());
        assertEquals(21L, t21.get("T"));
        assertEquals(List.of("com.apple.NanoCalculator.watchkitapp"), t21.get("BL"));
        assertEquals(Map.of(), t21.get("SD"));
        assertEquals(Boolean.TRUE, t21.get("DL"));
        assertEquals(Boolean.TRUE, t21.get("UI"));

        // Batch limit enforced on T=23.
        List<String> thirteen = new ArrayList<>();
        for (int i = 0; i < 13; i++) thirteen.add("com.example.app" + i);
        assertThrows(IllegalArgumentException.class, () -> AppSyncConduitCodec.encodeFetchAppInfo(thirteen));
        assertNotNull(AppSyncConduitCodec.encodeFetchAppInfo(thirteen.subList(0, 12)));

        // Bundle ID validation.
        assertTrue(AppSyncConduitCodec.validBundleId("com.apple.NanoCalculator.watchkitapp"));
        assertTrue(AppSyncConduitCodec.validBundleId("org.test_app-1"));
        for (String bad : List.of("", " ", "..", "com..evil", "com/evil", "com.app\nSTOP", "...")) {
            assertFalse("Expected invalid bundleId: " + bad, AppSyncConduitCodec.validBundleId(bad));
        }

        // describeInbound includes IA and IP counts and never leaks bundle IDs or names.
        byte[] t2 = AppleBinaryPropertyList.encode(Map.of(
                "T", 2L,
                "IA", List.of(Map.of("B", "com.secret.app", "P", "/app", "BE", true)),
                "IP", List.of("com.secret.placeholder")));
        String summary = AppSyncConduitCodec.describeInbound(t2);
        assertTrue(summary.contains("T=2"));
        assertTrue(summary.contains("IACount=1"));
        assertTrue(summary.contains("IPCount=1"));
        assertFalse(summary.contains("com.secret"));
    }

    @Test
    public void watchAppCatalogCodecEnforcesFailClosedInvariantsBudgetSheddingAndRedaction() {
        WatchAppCatalogCodec.AppEntry removable = new WatchAppCatalogCodec.AppEntry(
                "com.example.timer", "Timer Pro", Map.of("en", "Timer Pro", "ru", "Таймер"),
                "2.1", "210", AppSyncConduitCodec.APP_TYPE_USER, AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                "com.example.timer.ios", AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                true, false, false, true);
        WatchAppCatalogCodec.AppEntry placeholder = new WatchAppCatalogCodec.AppEntry(
                "com.apple.NanoBooks", "Books", Map.of("en", "Books"),
                null, null, AppSyncConduitCodec.APP_TYPE_SYSTEM, AppSyncConduitCodec.APP_MODE_WATCH_ONLY,
                null, AppSyncConduitCodec.REMOVABILITY_UNKNOWN, false, true, false, false);
        WatchAppCatalogCodec.AvailableSystemApp calc = new WatchAppCatalogCodec.AvailableSystemApp(
                "com.apple.NanoCalculator.watchkitapp", "Calculator", Map.of("en", "Calculator", "ru", "Калькулятор"),
                "1.0", "10", AppSyncConduitCodec.APP_TYPE_SYSTEM, AppSyncConduitCodec.APP_MODE_WATCH_ONLY, true);

        WatchAppCatalogCodec.Snapshot snap = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 4L, NOW_MS, true, true, true, true,
                List.of(removable, placeholder), List.of(calc),
                new WatchAppCatalogCodec.LastError("com.example.fail", "uninstall", 19L, "ACXErrorDomain"));

        assertFalse(removable.toString().contains("com.example.timer"));
        assertFalse(removable.toString().contains("Timer Pro"));
        assertFalse(calc.toString().contains("Calculator"));
        assertFalse(snap.toString().contains("Timer Pro"));

        String json = WatchAppCatalogCodec.encodeJson(snap);
        WatchAppCatalogCodec.Snapshot decoded = WatchAppCatalogCodec.decodeJson(json);
        assertEquals(snap, decoded);
        assertTrue(decoded.canUninstall("com.example.timer"));
        assertFalse(decoded.canUninstall("com.apple.NanoBooks"));
        assertTrue(decoded.canReinstall("com.apple.NanoCalculator.watchkitapp"));

        // Offline read-only clears all mutation flags and round-trips cleanly.
        WatchAppCatalogCodec.Snapshot offline = snap.asOfflineReadOnly();
        assertFalse(offline.canUninstall("com.example.timer"));
        assertFalse(offline.canReinstall("com.apple.NanoCalculator.watchkitapp"));
        assertEquals(offline, WatchAppCatalogCodec.decodeUtf8(WatchAppCatalogCodec.encodeUtf8(offline)));

        // Fail-closed: canUninstall=true rejected when removabilityObserved=false.
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, false, true,
                List.of(removable), List.of(), null));

        // Fail-closed: canUninstall=true rejected when removability != 1 or placeholder=true.
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.AppEntry(
                "com.example.bad", "Bad", Map.of(), null, null, 2, 2, null, 2, true, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.AppEntry(
                "com.example.bad", "Bad", Map.of(), null, null, 2, 2, null, 1, true, true, false, false));

        // Fail-closed: canReinstall=true rejected when availableSystemAppsObserved=false or already installed.
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, true, false,
                List.of(), List.of(calc), null));
        WatchAppCatalogCodec.AppEntry installedCalc = new WatchAppCatalogCodec.AppEntry(
                "com.apple.NanoCalculator.watchkitapp", "Calculator", Map.of(), null, null,
                1, 3, null, 1, true, false, false, false);
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, true, true,
                List.of(installedCalc), List.of(calc), null));

        // Fail-closed: duplicate bundle IDs rejected.
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, true, true,
                List.of(removable, removable), List.of(), null));

        // Size-budget shedding: huge localized names are shed automatically to stay <= 256 KiB.
        List<WatchAppCatalogCodec.AppEntry> many = new ArrayList<>();
        String longLocalized = "A".repeat(150);
        Map<String, String> bulkyLoc = new LinkedHashMap<>();
        for (String loc : List.of("", "en", "ru", "zh", "zh-Hans", "zh-Hant", "ko")) {
            bulkyLoc.put(loc, longLocalized);
        }
        for (int i = 0; i < 240; i++) {
            many.add(new WatchAppCatalogCodec.AppEntry(
                    "com.example.bulk.app" + i,
                    "App " + i,
                    bulkyLoc,
                    "1.0.0",
                    "100000",
                    2,
                    2,
                    "com.example.bulk.companion" + i,
                    1,
                    true,
                    false,
                    false,
                    false));
        }
        WatchAppCatalogCodec.Snapshot bulky = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 2L, NOW_MS, true, true, true, true, many, List.of(), null);
        byte[] encodedBulky = WatchAppCatalogCodec.encodeUtf8(bulky);
        assertTrue("Encoded JSON must stay <= 256 KiB, was " + encodedBulky.length,
                encodedBulky.length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
        WatchAppCatalogCodec.Snapshot decodedBulky = WatchAppCatalogCodec.decodeUtf8(encodedBulky);
        assertEquals(240, decodedBulky.installed().size());
        assertTrue("Localized names should have been shed to meet budget",
                decodedBulky.installed().get(0).localizedNames().isEmpty());
    }

    @Test
    public void sanitizeOptionalAndCodecStripOrRejectC1ControlsAndUnicodeWhitespace() {
        // C0, DEL, C1 (0x80..0x9F), and Unicode whitespace (NBSP, EN QUAD, IDEOGRAPHIC SPACE, BOM).
        assertNull(AppSyncConduitCodec.sanitizeOptional("\u0080\u0085\u009B\u009F", 64));
        assertNull(AppSyncConduitCodec.sanitizeOptional("\u00A0\u2000\u2003\u2028\u2029\u202F\u3000\uFEFF", 64));
        assertNull(AppSyncConduitCodec.sanitizeOptional(" \t\u0085\u00A0\u3000\uFEFF ", 64));
        assertEquals(
                "ClockApp",
                AppSyncConduitCodec.sanitizeOptional("\uFEFF\u00A0\u0085Clock\u009F\u007F\u0007App\u3000\u202F", 64));
        // Leading Unicode whitespace must not exhaust maxChars before visible content.
        assertEquals("Clock", AppSyncConduitCodec.sanitizeOptional("\u3000".repeat(200) + "Clock", 16));

        // Watch AppInfoRecord falls back to bundleId when display name is only C1/Unicode whitespace.
        AppSyncConduitCodec.AppInfoRecord info = new AppSyncConduitCodec.AppInfoRecord(
                "com.example.ws", "\u0085\u00A0\u3000\uFEFF", Map.of(),
                "\u00A0\u2003", "\u0085\u009F", 2, 2, null, null, null, null, false, false, null, null);
        assertEquals("com.example.ws", info.displayName());
        assertNull(info.shortVersion());
        assertNull(info.bundleVersion());

        // WatchAppCatalogCodec strips C1 on Java construction and rejects C1-only / Unicode-whitespace-only values.
        WatchAppCatalogCodec.AppEntry stripped = new WatchAppCatalogCodec.AppEntry(
                "com.example.c1", "\u00A0Foo\u0085Bar\u3000", Map.of("en", "Foo\u009FBar"),
                "\u00A01.0\u0085", "\uFEFF10\u009B", 2, 2, null, 0, false, false, false, false);
        assertEquals("FooBar", stripped.name());
        assertEquals("FooBar", stripped.localizedNames().get("en"));
        assertEquals("1.0", stripped.shortVersion());
        assertEquals("10", stripped.bundleVersion());

        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.AppEntry(
                "com.example.ws", "\u00A0\u3000\uFEFF", Map.of(), null, null, 2, 2, null, 0, false, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.AppEntry(
                "com.example.c1", "\u0085\u009F", Map.of(), null, null, 2, 2, null, 0, false, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.AppEntry(
                "com.example.ws", "Ok", Map.of(), "\u00A0\u2003", null, 2, 2, null, 0, false, false, false, false));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.LastError(
                "com.example.ws", "uninstall", 1L, "\u0085\u00A0\u3000"));

        // WatchAppCatalogCodec.decodeJson rejects wire JSON containing C1 control chars or Unicode-whitespace-only strings.
        WatchAppCatalogCodec.Snapshot clean = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, false, false,
                List.of(stripped), List.of(),
                new WatchAppCatalogCodec.LastError("com.example.c1", "uninstall", 1L, "ACXErrorDomain"));
        String cleanJson = WatchAppCatalogCodec.encodeJson(clean);
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppCatalogCodec.decodeJson(cleanJson.replace("\"FooBar\"", "\"Foo\\u0085Bar\"")));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppCatalogCodec.decodeJson(cleanJson.replace("\"FooBar\"", "\"\\u00a0\\u3000\\ufeff\"")));
        assertThrows(IllegalArgumentException.class,
                () -> WatchAppCatalogCodec.decodeJson(cleanJson.replace("\"ACXErrorDomain\"", "\"ACX\\u009fDomain\"")));
    }

    @Test
    public void snapshotCompleteMatchesReunionAndAppInfoOnly() {
        // Older watchOS versions without T=31 / T=35 still report complete=true once reunion & appInfo finish.
        WatchAppCatalogCodec.Snapshot legacyComplete = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, false, false, List.of(), List.of(), null);
        assertTrue(legacyComplete.complete());

        WatchAppCatalogCodec.Snapshot missingReunion = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, false, true, true, true, List.of(), List.of(), null);
        assertFalse(missingReunion.complete());

        WatchAppCatalogCodec.Snapshot missingAppInfo = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, false, true, true, List.of(), List.of(), null);
        assertFalse(missingAppInfo.complete());
    }

    @Test
    public void canReinstallAndPrepareInstallSystemAppRequireReunionComplete() {
        // Codec Snapshot constructor and JSON decode reject canReinstall=true when reunionComplete=false.
        WatchAppCatalogCodec.AvailableSystemApp calcCan = new WatchAppCatalogCodec.AvailableSystemApp(
                "com.apple.NanoCalculator.watchkitapp", "Calculator", Map.of("en", "Calculator"),
                "1.0", "10", AppSyncConduitCodec.APP_TYPE_SYSTEM, AppSyncConduitCodec.APP_MODE_WATCH_ONLY, true);
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, false, false, false, true, List.of(), List.of(calcCan), null));

        WatchAppCatalogCodec.Snapshot validForRewrite = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 1L, NOW_MS, true, true, false, true, List.of(), List.of(calcCan), null);
        String invalidReunionJson = WatchAppCatalogCodec.encodeJson(validForRewrite)
                .replace("\"reunionComplete\":true", "\"reunionComplete\":false");
        assertThrows(IllegalArgumentException.class, () -> WatchAppCatalogCodec.decodeJson(invalidReunionJson));

        // Session: T=31 arriving BEFORE T=2 must produce canReinstall=false and reject prepareInstallSystemApp.
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        byte[] t31 = AppleBinaryPropertyList.encode(Map.of(
                "T", 31L,
                "IL", List.of(Map.of(
                        "CFBundleIdentifier", "com.apple.NanoCalculator.watchkitapp",
                        "n", "Calculator",
                        "applicationType", 1L,
                        "applicationMode", 3L))));
        session.receive(t31, null, NOW_MS).destroy();
        WatchAppCatalogCodec.Snapshot preReunion = session.snapshot();
        assertFalse(preReunion.reunionComplete());
        assertTrue(preReunion.availableSystemAppsObserved());
        assertEquals(1, preReunion.availableSystem().size());
        assertFalse(preReunion.availableSystem().get(0).canReinstall());
        assertFalse(preReunion.canReinstall("com.apple.NanoCalculator.watchkitapp"));
        assertEquals(preReunion, WatchAppCatalogCodec.decodeJson(WatchAppCatalogCodec.encodeJson(preReunion)));
        assertThrows(IllegalArgumentException.class, () -> session.prepareInstallSystemApp(
                "com.apple.NanoCalculator.watchkitapp", UUID.randomUUID(), NOW_MS + 10));

        // Once T=2 arrives without Calculator installed, canReinstall becomes true and prepareInstallSystemApp succeeds.
        byte[] t2 = AppleBinaryPropertyList.encode(Map.of(
                "T", 2L,
                "IA", List.of(Map.of("B", "com.example.other", "P", "/app", "BE", Boolean.TRUE))));
        session.receive(t2, null, NOW_MS + 100).destroy();
        WatchAppCatalogCodec.Snapshot postReunion = session.snapshot();
        assertTrue(postReunion.reunionComplete());
        assertTrue(postReunion.canReinstall("com.apple.NanoCalculator.watchkitapp"));
        AppConduitCatalogSession.OutboundFrame installFrame = session.prepareInstallSystemApp(
                "com.apple.NanoCalculator.watchkitapp", UUID.randomUUID(), NOW_MS + 110);
        assertEquals(AppConduitCatalogSession.RpcKind.INSTALL_SYSTEM_APP, installFrame.kind());
        installFrame.destroy();
    }

    @Test
    public void unsolicitedT33BeforeT35DoesNotSuppressT34Fetch() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        String emptyDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);

        // Unsolicited T=33 arrives before any T=35.
        session.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 33L, "BI", "com.example.one", "R", 1L)),
                null, NOW_MS).destroy();
        assertTrue(session.snapshot().removabilityObserved());

        // recordExternalReunionSync MUST still emit T=34 because full T=35 has not arrived.
        List<AppConduitCatalogSession.OutboundFrame> extFollowUps =
                session.recordExternalReunionSync(UUID.randomUUID().toString(), NOW_MS + 100);
        assertTrue("Expected T=34 after unsolicited T=33",
                extFollowUps.stream().anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        extFollowUps.forEach(AppConduitCatalogSession.OutboundFrame::destroy);

        // beginRefresh while T=1 is in flight MUST also still emit T=34 when no T=34 was registered.
        AppConduitCatalogSession.RefreshPlan coalescedPlan =
                session.beginRefresh(emptyDbu, 0L, UUID.randomUUID(), NOW_MS + 200);
        assertTrue("Expected coalesced refresh to still emit T=34 before T=35",
                coalescedPlan.frames().stream()
                        .anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        coalescedPlan.destroy();

        // T=2 after cooldown MUST still emit T=34 before T=35 arrives.
        AppConduitCatalogSession.ReceiveResult r2 = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 2L,
                        "IA", List.of(Map.of("B", "com.example.one", "P", "/app", "BE", Boolean.TRUE)))),
                null, NOW_MS + 10_000L);
        assertTrue("Expected T=2 follow-up to emit T=34 before T=35",
                r2.followUps().stream().anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        r2.destroy();

        // Once T=35 arrives, fullRemovabilityFetched suppresses redundant T=34 on external sync & T=2.
        session.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 35L, "RA", Map.of("com.example.one", 1L))),
                null, NOW_MS + 11_000L).destroy();
        List<AppConduitCatalogSession.OutboundFrame> afterT35Ext =
                session.recordExternalReunionSync(UUID.randomUUID().toString(), NOW_MS + 20_000L);
        assertFalse("T=34 must not re-fire on external sync after T=35",
                afterT35Ext.stream().anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY));
        afterT35Ext.forEach(AppConduitCatalogSession.OutboundFrame::destroy);
    }

    @Test
    public void appInfoBatchInFlightRecoversViaRollbackAndExpiryAndFallbackResetsOnFreshRefresh() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        String emptyDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);

        // 1. Immediate rollback on failed send puts batch 1 back at front of queue and clears in-flight wedge.
        List<Map<String, Object>> ia = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            ia.add(Map.of("B", "com.example.batch" + i, "P", "/app" + i, "BE", Boolean.TRUE));
        }
        AppConduitCatalogSession.ReceiveResult r2 = session.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 2L, "IA", ia)), null, NOW_MS);
        AppConduitCatalogSession.OutboundFrame batch1 = r2.followUps().stream()
                .filter(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO)
                .findFirst()
                .orElseThrow();
        // Simulate send failure before registerSent -> rollbackFailedSend.
        session.rollbackFailedSend(batch1);
        r2.destroy();

        // Subsequent T=4 install update MUST immediately re-dispatch batch 1 starting at batch0 (at front of queue).
        AppConduitCatalogSession.ReceiveResult retryResult = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 4L,
                        "IA", List.of(Map.of("B", "com.example.extra", "P", "/extra", "BE", Boolean.TRUE)))),
                null, NOW_MS + 500L);
        AppConduitCatalogSession.OutboundFrame retriedBatch = retryResult.followUps().stream()
                .filter(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO)
                .findFirst()
                .orElse(null);
        assertNotNull("Expected immediate T=23 re-dispatch after rollbackFailedSend", retriedBatch);
        Map<?, ?> retriedMap = (Map<?, ?>) AppleBinaryPropertyList.decode(retriedBatch.payload());
        List<?> retriedIds = (List<?>) retriedMap.get("BL");
        assertEquals(12, retriedIds.size());
        assertEquals("com.example.batch0", retriedIds.get(0));
        // Do NOT registerSent AND do NOT call rollbackFailedSend: test TTL expiry defense-in-depth!
        retryResult.destroy();

        // Before TTL expires, orphaned batch suppresses duplicate dispatch.
        AppConduitCatalogSession.ReceiveResult beforeExpiry = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 4L,
                        "IA", List.of(Map.of("B", "com.example.extra2", "P", "/extra2", "BE", Boolean.TRUE)))),
                null, NOW_MS + 10_000L);
        assertTrue(beforeExpiry.followUps().stream()
                .noneMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO));
        beforeExpiry.destroy();

        // After TTL (>= 180_000ms), pruneExpired clears appInfoBatchInFlight and recovers orphaned batch.
        AppConduitCatalogSession.ReceiveResult afterExpiry = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 4L,
                        "IA", List.of(Map.of("B", "com.example.extra3", "P", "/extra3", "BE", Boolean.TRUE)))),
                null, NOW_MS + 200_000L);
        AppConduitCatalogSession.OutboundFrame recoveredBatch = afterExpiry.followUps().stream()
                .filter(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_APP_INFO)
                .findFirst()
                .orElse(null);
        assertNotNull("Expected orphaned appInfoBatchInFlight to recover after TTL expiry", recoveredBatch);
        Map<?, ?> recoveredMap = (Map<?, ?>) AppleBinaryPropertyList.decode(recoveredBatch.payload());
        assertEquals("com.example.batch0", ((List<?>) recoveredMap.get("BL")).get(0));
        afterExpiry.destroy();

        // 2. Non-Blocking 1: fallbackBundleIdListSent resets on each fresh beginRefresh T=1.
        AppConduitCatalogSession fallbackSession = new AppConduitCatalogSession(PAIR, EPOCH);
        AppConduitCatalogSession.RefreshPlan firstRefresh =
                fallbackSession.beginRefresh(emptyDbu, 0L, UUID.randomUUID(), NOW_MS);
        String t1Uuid1 = UUID.randomUUID().toString();
        fallbackSession.registerSent(firstRefresh.frames().get(0), t1Uuid1, NOW_MS);
        firstRefresh.destroy();
        AppConduitCatalogSession.ReceiveResult emptyT2First = fallbackSession.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 2L, "IA", List.of())), t1Uuid1, NOW_MS + 100);
        assertTrue("First empty T=2 must emit T=28 fallback",
                emptyT2First.followUps().stream()
                        .anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_BUNDLE_IDS));
        emptyT2First.destroy();

        // Fresh beginRefresh emits new T=1 and resets fallbackBundleIdListSent so empty T=2 triggers T=28 again.
        AppConduitCatalogSession.RefreshPlan secondRefresh =
                fallbackSession.beginRefresh(emptyDbu, 0L, UUID.randomUUID(), NOW_MS + 200);
        String t1Uuid2 = UUID.randomUUID().toString();
        fallbackSession.registerSent(secondRefresh.frames().get(0), t1Uuid2, NOW_MS + 200);
        secondRefresh.destroy();
        AppConduitCatalogSession.ReceiveResult emptyT2Second = fallbackSession.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 2L, "IA", List.of())), t1Uuid2, NOW_MS + 300);
        assertTrue("Second fresh refresh empty T=2 must emit T=28 fallback again",
                emptyT2Second.followUps().stream()
                        .anyMatch(f -> f.kind() == AppConduitCatalogSession.RpcKind.FETCH_BUNDLE_IDS));
        emptyT2Second.destroy();
    }

    @Test
    public void lastErrorCodeClampsExtreme64BitValuesToSafeJsonIntBounds() {
        // Direct LastError rejects out-of-range codes without overflow on Long.MIN_VALUE.
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.LastError(
                "com.example.a", "uninstall", Long.MAX_VALUE, "ACXErrorDomain"));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.LastError(
                "com.example.a", "uninstall", Long.MIN_VALUE, "ACXErrorDomain"));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.LastError(
                "com.example.a", "install", WatchAppCatalogCodec.MAX_SAFE_JSON_INT + 1L, "ACXErrorDomain"));
        assertThrows(IllegalArgumentException.class, () -> new WatchAppCatalogCodec.LastError(
                "com.example.a", "install", -WatchAppCatalogCodec.MAX_SAFE_JSON_INT - 1L, "ACXErrorDomain"));

        // Exact boundary values succeed.
        assertEquals(WatchAppCatalogCodec.MAX_SAFE_JSON_INT, new WatchAppCatalogCodec.LastError(
                "com.example.a", "uninstall", WatchAppCatalogCodec.MAX_SAFE_JSON_INT, "ACXErrorDomain").code());
        assertEquals(-WatchAppCatalogCodec.MAX_SAFE_JSON_INT, new WatchAppCatalogCodec.LastError(
                "com.example.a", "install", -WatchAppCatalogCodec.MAX_SAFE_JSON_INT, "ACXErrorDomain").code());

        // Session clamps Long.MAX_VALUE and Long.MIN_VALUE from Watch wire errors and round-trips through JSON.
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 5L, "BI", "com.example.max", "ED", "ACXErrorDomain", "E", Long.MAX_VALUE)),
                null, NOW_MS).destroy();
        WatchAppCatalogCodec.Snapshot maxSnap = session.snapshot();
        assertNotNull(maxSnap.lastError());
        assertEquals(WatchAppCatalogCodec.MAX_SAFE_JSON_INT, maxSnap.lastError().code());
        assertEquals(maxSnap, WatchAppCatalogCodec.decodeJson(WatchAppCatalogCodec.encodeJson(maxSnap)));

        session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 32L, "BI", "com.example.min", "ED", "ACXErrorDomain", "E", Long.MIN_VALUE)),
                null, NOW_MS + 100).destroy();
        WatchAppCatalogCodec.Snapshot minSnap = session.snapshot();
        assertNotNull(minSnap.lastError());
        assertEquals(-WatchAppCatalogCodec.MAX_SAFE_JSON_INT, minSnap.lastError().code());
        assertEquals(minSnap, WatchAppCatalogCodec.decodeJson(WatchAppCatalogCodec.encodeJson(minSnap)));
    }

    @Test
    public void worstCase512CjkAppsAndOfflineReadOnlyAlwaysFitWithin256KiB() {
        String cjkName = "時計アプリ監視管理ツール".repeat(14); // 154 CJK chars (~462 UTF-8 bytes)
        String cjkShortVer = "版本".repeat(32); // 64 CJK chars (~192 UTF-8 bytes)
        Map<String, String> cjkLoc = new LinkedHashMap<>();
        for (String loc : List.of("", "en", "ru", "zh", "zh-Hans", "zh-Hant", "ko")) {
            cjkLoc.put(loc, cjkName);
        }

        // Case 1: 512 installed + 128 available with realistic bundle IDs & huge CJK names/localizedNames.
        List<WatchAppCatalogCodec.AppEntry> installed512 = new ArrayList<>(WatchAppCatalogCodec.MAX_INSTALLED);
        for (int i = 0; i < WatchAppCatalogCodec.MAX_INSTALLED; i++) {
            installed512.add(new WatchAppCatalogCodec.AppEntry(
                    "com.example.watch.installed.app" + i,
                    cjkName,
                    cjkLoc,
                    cjkShortVer,
                    cjkShortVer,
                    AppSyncConduitCodec.APP_TYPE_USER,
                    AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                    "com.example.ios.companion.app" + i,
                    AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                    true,
                    false,
                    true,
                    true));
        }
        List<WatchAppCatalogCodec.AvailableSystemApp> available128 =
                new ArrayList<>(WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM);
        for (int i = 0; i < WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM; i++) {
            available128.add(new WatchAppCatalogCodec.AvailableSystemApp(
                    "com.apple.NanoSystemApp" + i,
                    cjkName,
                    cjkLoc,
                    cjkShortVer,
                    cjkShortVer,
                    AppSyncConduitCodec.APP_TYPE_SYSTEM,
                    AppSyncConduitCodec.APP_MODE_WATCH_ONLY,
                    true));
        }
        WatchAppCatalogCodec.Snapshot worstCase = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 99L, NOW_MS, true, true, true, true,
                installed512, available128,
                new WatchAppCatalogCodec.LastError("com.example.watch.installed.app0", "uninstall", 42L, "ACXErrorDomain"));

        byte[] liveUtf8 = WatchAppCatalogCodec.encodeUtf8(worstCase);
        assertTrue("Live 512+128 CJK catalog must fit <= 256 KiB, was " + liveUtf8.length,
                liveUtf8.length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
        WatchAppCatalogCodec.Snapshot decodedLive = WatchAppCatalogCodec.decodeUtf8(liveUtf8);
        assertEquals(WatchAppCatalogCodec.MAX_INSTALLED, decodedLive.installed().size());
        assertEquals(WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM, decodedLive.availableSystem().size());
        assertEquals("com.example.watch.installed.app511", decodedLive.installed().get(511).bundleId());
        assertEquals("com.apple.NanoSystemApp127", decodedLive.availableSystem().get(127).bundleId());

        WatchAppCatalogCodec.Snapshot offline = worstCase.asOfflineReadOnly();
        byte[] offlineUtf8 = WatchAppCatalogCodec.encodeUtf8(offline);
        assertTrue("Offline 512+128 CJK catalog must fit <= 256 KiB, was " + offlineUtf8.length,
                offlineUtf8.length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
        WatchAppCatalogCodec.Snapshot decodedOffline = WatchAppCatalogCodec.decodeUtf8(offlineUtf8);
        assertEquals(WatchAppCatalogCodec.MAX_INSTALLED, decodedOffline.installed().size());
        assertEquals(WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM, decodedOffline.availableSystem().size());
        assertFalse(decodedOffline.canUninstall("com.example.watch.installed.app0"));
        assertFalse(decodedOffline.canReinstall("com.apple.NanoSystemApp0"));

        // Case 2: Absolute theoretical maximum — 255-char bundleIds x (512 + 128) + 160-char CJK names + offline.
        String pad240 = "a".repeat(240);
        List<WatchAppCatalogCodec.AppEntry> maxBundleInstalled = new ArrayList<>(WatchAppCatalogCodec.MAX_INSTALLED);
        for (int i = 0; i < WatchAppCatalogCodec.MAX_INSTALLED; i++) {
            maxBundleInstalled.add(new WatchAppCatalogCodec.AppEntry(
                    String.format("c.%s.%04d", pad240, i),
                    cjkName,
                    Map.of(),
                    null,
                    null,
                    AppSyncConduitCodec.APP_TYPE_USER,
                    AppSyncConduitCodec.APP_MODE_INDEPENDENT,
                    null,
                    AppSyncConduitCodec.REMOVABILITY_POSSIBLE_AND_ALLOWED,
                    true,
                    false,
                    false,
                    false));
        }
        List<WatchAppCatalogCodec.AvailableSystemApp> maxBundleAvailable =
                new ArrayList<>(WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM);
        for (int i = 0; i < WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM; i++) {
            maxBundleAvailable.add(new WatchAppCatalogCodec.AvailableSystemApp(
                    String.format("s.%s.%04d", pad240, i),
                    cjkName,
                    Map.of(),
                    null,
                    null,
                    AppSyncConduitCodec.APP_TYPE_SYSTEM,
                    AppSyncConduitCodec.APP_MODE_WATCH_ONLY,
                    true));
        }
        WatchAppCatalogCodec.Snapshot absoluteMax = new WatchAppCatalogCodec.Snapshot(
                1, PAIR, EPOCH, 100L, NOW_MS, true, true, true, true,
                maxBundleInstalled, maxBundleAvailable, null);
        byte[] absMaxOfflineUtf8 = WatchAppCatalogCodec.encodeUtf8(absoluteMax.asOfflineReadOnly());
        assertTrue("Absolute max 255-char bundleId 512+128 offline catalog must fit <= 256 KiB, was "
                        + absMaxOfflineUtf8.length,
                absMaxOfflineUtf8.length <= WatchAppCatalogCodec.MAX_JSON_BYTES);
        WatchAppCatalogCodec.Snapshot decodedAbsMax = WatchAppCatalogCodec.decodeUtf8(absMaxOfflineUtf8);
        assertEquals(WatchAppCatalogCodec.MAX_INSTALLED, decodedAbsMax.installed().size());
        assertEquals(WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM, decodedAbsMax.availableSystem().size());
        assertEquals(String.format("c.%s.%04d", pad240, 511), decodedAbsMax.installed().get(511).bundleId());
    }

    @Test
    public void watchAppCatalogStoreSavesLoadsRejectsForeignPairAndClearsSafely() throws IOException {
        Path tempDir = Files.createTempDirectory("watch-apps-store-");
        try {
            WatchAppCatalogStore.clearAll(null);
            assertNull(WatchAppCatalogStore.load(null, PAIR));
            assertNull(WatchAppCatalogStore.load(tempDir, PAIR));

            WatchAppCatalogCodec.Snapshot snap = new WatchAppCatalogCodec.Snapshot(
                    1, PAIR, EPOCH, 7L, NOW_MS, true, true, true, true,
                    List.of(new WatchAppCatalogCodec.AppEntry(
                            "com.example.one", "One", Map.of("en", "One"), "1.0", "1",
                            2, 2, null, 1, true, false, false, false)),
                    List.of(),
                    null);
            WatchAppCatalogStore.save(tempDir, snap);
            assertEquals(snap, WatchAppCatalogStore.load(tempDir, PAIR));
            assertNull(WatchAppCatalogStore.load(tempDir, UUID.randomUUID()));

            WatchAppCatalogStore.clearAll(tempDir);
            assertNull(WatchAppCatalogStore.load(tempDir, PAIR));
        } finally {
            Files.deleteIfExists(tempDir.resolve(WatchAppCatalogStore.FILE_NAME));
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void sessionHydratesInBatchesCoalescesRefreshAndEnforcesFailClosedMutations() {
        AppConduitCatalogSession session = new AppConduitCatalogSession(PAIR, EPOCH);
        String emptyDbu = AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR);
        UUID req1 = UUID.randomUUID();
        UUID req2 = UUID.randomUUID();

        // Start refresh -> T=1, T=30, T=34.
        AppConduitCatalogSession.RefreshPlan plan1 = session.beginRefresh(emptyDbu, 0L, req1, NOW_MS);
        assertEquals(3, plan1.frames().size());
        assertNull(plan1.coalescedMessageUuid());
        assertEquals(AppConduitCatalogSession.RpcKind.REUNION_SYNC, plan1.frames().get(0).kind());
        assertEquals(AppConduitCatalogSession.RpcKind.FETCH_AVAILABLE_SYSTEM_APPS, plan1.frames().get(1).kind());
        assertEquals(AppConduitCatalogSession.RpcKind.FETCH_REMOVABILITY, plan1.frames().get(2).kind());

        String uuidT1 = UUID.randomUUID().toString().toUpperCase();
        String uuidT30 = UUID.randomUUID().toString().toUpperCase();
        String uuidT34 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(plan1.frames().get(0), uuidT1, NOW_MS);
        session.registerSent(plan1.frames().get(1), uuidT30, NOW_MS);
        session.registerSent(plan1.frames().get(2), uuidT34, NOW_MS);
        plan1.destroy();

        // Concurrent refresh coalesces onto in-flight T=1 instead of emitting duplicates.
        AppConduitCatalogSession.RefreshPlan plan2 = session.beginRefresh(emptyDbu, 0L, req2, NOW_MS + 100);
        assertTrue(plan2.frames().isEmpty());
        assertEquals(uuidT1, plan2.coalescedMessageUuid());
        plan2.destroy();

        // Build T=2 with 25 apps -> expects 12 + 12 + 1 T=23 batches, completing BOTH req1 & req2 on T=2.
        List<Map<String, Object>> ia = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            ia.add(Map.of("B", "com.example.app" + i, "P", "/app" + i, "BE", Boolean.TRUE));
        }
        byte[] t2 = AppleBinaryPropertyList.encode(Map.of(
                "T", 2L,
                "IA", ia,
                "IP", List.of("com.apple.NanoBooks"),
                "DBU", UUID.randomUUID().toString().toUpperCase(),
                "DBS", 42L));
        AppConduitCatalogSession.ReceiveResult r2 = session.receive(t2, uuidT1, NOW_MS + 200);
        assertTrue(r2.snapshotChanged());
        assertEquals(2, r2.completedRequests().size());
        assertTrue(r2.completedRequests().contains(new AppConduitCatalogSession.CompletedRequest(req1, true)));
        assertTrue(r2.completedRequests().contains(new AppConduitCatalogSession.CompletedRequest(req2, true)));
        assertEquals(1, r2.followUps().size());
        assertEquals(AppConduitCatalogSession.RpcKind.FETCH_APP_INFO, r2.followUps().get(0).kind());
        Map<?, ?> batch1 = (Map<?, ?>) AppleBinaryPropertyList.decode(r2.followUps().get(0).payload());
        assertEquals(12, ((List<?>) batch1.get("BL")).size());
        assertFalse(session.snapshot().appInfoComplete());

        // Hydrate batch 1 -> batch 2 (12) -> batch 3 (1).
        String batchUuid = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(r2.followUps().get(0), batchUuid, NOW_MS + 210);
        r2.destroy();
        AppConduitCatalogSession.ReceiveResult r24_1 = session.receive(
                encodeAppInfoResponse(0, 12, true), batchUuid, NOW_MS + 300);
        assertEquals(1, r24_1.followUps().size());
        Map<?, ?> batch2 = (Map<?, ?>) AppleBinaryPropertyList.decode(r24_1.followUps().get(0).payload());
        assertEquals(12, ((List<?>) batch2.get("BL")).size());
        String batchUuid2 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(r24_1.followUps().get(0), batchUuid2, NOW_MS + 310);
        r24_1.destroy();

        AppConduitCatalogSession.ReceiveResult r24_2 = session.receive(
                encodeAppInfoResponse(12, 24, false), batchUuid2, NOW_MS + 400);
        assertEquals(1, r24_2.followUps().size());
        Map<?, ?> batch3 = (Map<?, ?>) AppleBinaryPropertyList.decode(r24_2.followUps().get(0).payload());
        assertEquals(1, ((List<?>) batch3.get("BL")).size());
        String batchUuid3 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(r24_2.followUps().get(0), batchUuid3, NOW_MS + 410);
        r24_2.destroy();

        AppConduitCatalogSession.ReceiveResult r24_3 = session.receive(
                encodeAppInfoResponse(24, 25, false), batchUuid3, NOW_MS + 500);
        assertTrue(r24_3.followUps().isEmpty());
        assertTrue(session.snapshot().appInfoComplete());
        r24_3.destroy();

        // Before T=35 removability arrives, uninstall MUST fail closed even though isDeletable=true was in IL!
        assertFalse(session.snapshot().removabilityObserved());
        assertThrows(IllegalArgumentException.class,
                () -> session.prepareUninstall("com.example.app0", UUID.randomUUID(), NOW_MS + 550));

        // Receive T=35 removability: app0=1 (removable), app1=2 (disallowed), app2=3 (not possible).
        byte[] t35 = AppleBinaryPropertyList.encode(Map.of(
                "T", 35L,
                "RA", Map.of("com.example.app0", 1L, "com.example.app1", 2L, "com.example.app2", 3L),
                "RU", UUID.randomUUID().toString().toUpperCase(),
                "RS", 9L));
        session.receive(t35, uuidT34, NOW_MS + 600).destroy();
        WatchAppCatalogCodec.Snapshot afterRem = session.snapshot();
        assertTrue(afterRem.removabilityObserved());
        assertTrue(afterRem.canUninstall("com.example.app0"));
        assertFalse(afterRem.canUninstall("com.example.app1"));
        assertFalse(afterRem.canUninstall("com.example.app2"));
        assertFalse(afterRem.canUninstall("com.apple.NanoBooks")); // placeholder
        assertThrows(IllegalArgumentException.class,
                () -> session.prepareUninstall("com.example.app1", UUID.randomUUID(), NOW_MS + 610));
        assertThrows(IllegalArgumentException.class,
                () -> session.prepareUninstall("com.apple.NanoBooks", UUID.randomUUID(), NOW_MS + 610));

        // Uninstall app0 -> urgent T=3 -> bare {"T": 5} removes app0 & completes request.
        UUID uninstallReq = UUID.randomUUID();
        AppConduitCatalogSession.OutboundFrame t3Frame =
                session.prepareUninstall("com.example.app0", uninstallReq, NOW_MS + 620);
        assertTrue(t3Frame.urgent());
        String uuidT3 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(t3Frame, uuidT3, NOW_MS + 620);
        t3Frame.destroy();

        AppConduitCatalogSession.ReceiveResult r5 = session.receive(
                AppleBinaryPropertyList.encode(Map.of("T", 5L)), uuidT3, NOW_MS + 700);
        assertEquals(List.of(new AppConduitCatalogSession.CompletedRequest(uninstallReq, true)),
                r5.completedRequests());
        assertFalse(session.snapshot().installed().stream().anyMatch(e -> "com.example.app0".equals(e.bundleId())));
        r5.destroy();

        // Available system apps T=31 -> install T=21 -> T=22 placeholder -> T=32 failure clears placeholder.
        byte[] t31 = AppleBinaryPropertyList.encode(Map.of(
                "T", 31L,
                "IL", List.of(Map.of(
                        "CFBundleIdentifier", "com.apple.NanoCalculator.watchkitapp",
                        "n", "Calculator",
                        "applicationType", 1L,
                        "applicationMode", 3L))));
        session.receive(t31, uuidT30, NOW_MS + 800).destroy();
        assertTrue(session.snapshot().canReinstall("com.apple.NanoCalculator.watchkitapp"));

        UUID installReq = UUID.randomUUID();
        AppConduitCatalogSession.OutboundFrame t21Frame = session.prepareInstallSystemApp(
                "com.apple.NanoCalculator.watchkitapp", installReq, NOW_MS + 810);
        assertTrue(t21Frame.urgent());
        String uuidT21 = UUID.randomUUID().toString().toUpperCase();
        session.registerSent(t21Frame, uuidT21, NOW_MS + 810);
        t21Frame.destroy();

        AppConduitCatalogSession.ReceiveResult r22 = session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 22L, "BL", List.of("com.apple.NanoCalculator.watchkitapp"))),
                uuidT21, NOW_MS + 900);
        assertEquals(List.of(new AppConduitCatalogSession.CompletedRequest(installReq, true)),
                r22.completedRequests());
        r22.destroy();
        WatchAppCatalogCodec.Snapshot withPlaceholder = session.snapshot();
        assertTrue(withPlaceholder.installed().stream()
                .anyMatch(e -> "com.apple.NanoCalculator.watchkitapp".equals(e.bundleId())
                        && e.placeholder() && !e.canUninstall()));
        assertFalse(withPlaceholder.canReinstall("com.apple.NanoCalculator.watchkitapp"));

        // T=32 failure clears placeholder and sets lastError.
        session.receive(
                AppleBinaryPropertyList.encode(Map.of(
                        "T", 32L,
                        "BI", "com.apple.NanoCalculator.watchkitapp",
                        "ED", "ACXErrorDomain",
                        "E", 24L)),
                null, NOW_MS + 1000).destroy();
        WatchAppCatalogCodec.Snapshot afterFail = session.snapshot();
        assertNotNull(afterFail.lastError());
        assertEquals("install", afterFail.lastError().action());
        assertEquals(24L, afterFail.lastError().code());
        assertTrue(afterFail.canReinstall("com.apple.NanoCalculator.watchkitapp"));
    }

    @Test
    public void trackerCommandPolicyAndDispatcherSupportWatchAppsCommandsAndDisconnectReset() {
        assertTrue(OperationalCommandPolicy.isAllowed("REQUEST_WATCH_APPS"));
        assertTrue(OperationalCommandPolicy.isAllowed("UNINSTALL_WATCH_APP:com.example.watchapp"));
        assertTrue(OperationalCommandPolicy.isAllowed("INSTALL_SYSTEM_WATCH_APP:com.apple.NanoMaps"));
        assertFalse(OperationalCommandPolicy.isAllowed("UNINSTALL_WATCH_APP:../evil"));
        assertFalse(OperationalCommandPolicy.isAllowed("INSTALL_SYSTEM_WATCH_APP:"));

        List<BridgeCommandCodec.Status> statuses = new ArrayList<>();
        OperationalRequestTracker tracker = new OperationalRequestTracker(16, statuses::add);
        UUID epoch = tracker.newEpoch();
        UUID reqOk = UUID.randomUUID();
        UUID reqFail = UUID.randomUUID();
        var r1 = new BridgeCommandCodec.Request(reqOk, epoch, 61_000L, "REQUEST_WATCH_APPS");
        var r2 = new BridgeCommandCodec.Request(reqFail, epoch, 61_000L, "UNINSTALL_WATCH_APP:com.example.a");
        assertTrue(tracker.accept(r1, 1_000L, () -> true));
        assertTrue(tracker.accept(r2, 1_000L, () -> true));
        tracker.idsQueued(r1, AppSyncConduitCodec.TOPIC, UUID.randomUUID().toString(), 2);
        tracker.idsQueued(r2, AppSyncConduitCodec.TOPIC, UUID.randomUUID().toString(), 5);
        tracker.completeAppSyncRequest(reqOk, true, 1_500L);
        tracker.completeAppSyncRequest(reqFail, false, 1_500L);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, statuses.get(statuses.size() - 2).stage());
        assertEquals(BridgeCommandCodec.Stage.FAILED, statuses.get(statuses.size() - 1).stage());

        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] notifications = {0};
        BridgeIpcDispatcher.OnWatchAppsListener listener = () -> notifications[0]++;
        dispatcher.updateConnectionState(false, "test");
        dispatcher.updateConnectionState(true, "test");
        dispatcher.addWatchAppsListener(listener);
        try {
            WatchAppCatalogCodec.Snapshot snap = new WatchAppCatalogCodec.Snapshot(
                    1, PAIR, epoch, 1L, NOW_MS, true, true, true, true, List.of(), List.of(), null);
            dispatcher.observeWatchApps(snap);
            assertEquals(snap, dispatcher.watchApps(PAIR, epoch));
            assertEquals(1, notifications[0]);
            dispatcher.updateConnectionState(false, "test");
            assertNull(dispatcher.watchApps(PAIR, epoch));
        } finally {
            dispatcher.removeWatchAppsListener(listener);
            dispatcher.updateConnectionState(false, "test");
        }
    }

    @Test
    public void sendAppSyncConduitSetsWireExpiryOnlyWhenExpectingReply() {
        SecureRandom random = new SecureRandom();
        AppleNetworkRelayInnerAddresses addresses = AppleNetworkRelayInnerAddresses.generate(random);
        byte[] localD = addresses.initiatorClassD();
        byte[] remoteD = addresses.responderClassD();
        byte[] localC = addresses.initiatorClassC();
        byte[] remoteC = addresses.responderClassC();
        try (IdsModernSessionCoordinator coord = new IdsModernSessionCoordinator(
                random, 100L, localD, remoteD, localC, remoteC,
                "20314253-6475-8697-a8b9-cadbecfd0e1f", true)) {
            long expiry = AppSyncConduitCodec.expiryForUnixMillis(NOW_MS, 120L);
            byte[] t3 = AppSyncConduitCodec.encodeUninstall("com.example.watchapp");
            try (IdsModernSessionCoordinator.Output sent =
                         coord.sendAppSyncConduit(true, t3, expiry, true, null)) {
                IdsModernSessionCoordinator.SessionEvent ev = findDataSent(sent);
                assertNotNull("Expected DATA_SENT for urgent T=3", ev);
                assertEquals(IdsSocketPairCodec.COMMAND_DICTIONARY, ev.command);
                assertTrue((ev.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE) != 0);
                assertTrue((ev.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY) != 0);
            }
            byte[] reply29 = AppSyncConduitCodec.encodeEmptyCompanionCatalogReply(
                    28, AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR));
            try (IdsModernSessionCoordinator.Output sentReply =
                         coord.sendAppSyncConduit(false, reply29, 0L, false, UUID.randomUUID().toString())) {
                IdsModernSessionCoordinator.SessionEvent ev = findDataSent(sentReply);
                assertNotNull("Expected DATA_SENT for empty companion reply", ev);
                assertEquals(IdsSocketPairCodec.COMMAND_DICTIONARY, ev.command);
                assertEquals(0, ev.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
                assertEquals(0, ev.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY);
            }
            byte[] ack27 = AppSyncConduitCodec.encodeAckAppEvents(
                    AppSyncConduitCodec.emptyCatalogDatabaseUuid(PAIR), 0L);
            try (IdsModernSessionCoordinator.Output sentOneWay =
                         coord.sendAppSyncConduit(false, ack27, 0L, false, null)) {
                IdsModernSessionCoordinator.SessionEvent ev = findDataSent(sentOneWay);
                assertNotNull("Expected DATA_SENT for one-way frame", ev);
                assertEquals(IdsSocketPairCodec.COMMAND_DICTIONARY, ev.command);
                assertEquals(0, ev.flags & IdsSocketPairCodec.FLAG_EXPECTS_PEER_RESPONSE);
                assertEquals(0, ev.flags & IdsSocketPairCodec.FLAG_HAS_EXPIRY);
            }
        } finally {
            addresses.destroy();
            Arrays.fill(localD, (byte) 0);
            Arrays.fill(remoteD, (byte) 0);
            Arrays.fill(localC, (byte) 0);
            Arrays.fill(remoteC, (byte) 0);
        }
    }

    private static IdsModernSessionCoordinator.SessionEvent findDataSent(IdsModernSessionCoordinator.Output output) {
        for (IdsModernSessionCoordinator.SessionEvent ev : output.events()) {
            if (ev.type == IdsModernSessionCoordinator.EventType.DATA_SENT
                    && AppSyncConduitCodec.TOPIC.equals(ev.topic)) {
                return ev;
            }
        }
        return null;
    }

    private static byte[] encodeAppInfoResponse(int startInclusive, int endExclusive, boolean markDeletable) {
        List<Map<String, Object>> il = new ArrayList<>();
        for (int i = startInclusive; i < endExclusive; i++) {
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("CFBundleIdentifier", "com.example.app" + i);
            app.put("n", "App " + i);
            app.put("CFBundleShortVersionString", "1." + i);
            app.put("applicationType", 2L);
            app.put("applicationMode", 2L);
            app.put("isDeletable", markDeletable);
            app.put("localizedInfoPlistStrings", Map.of(
                    "en_US", Map.of("CFBundleDisplayName", "App " + i),
                    "ru_RU", Map.of("CFBundleDisplayName", "Приложение " + i)));
            il.add(app);
        }
        return AppleBinaryPropertyList.encode(Map.of("T", 24L, "IL", il));
    }

    /** Synthesizes a valid bplist00 array containing {@code count} distinct integer objects. */
    private static byte[] buildLargeArrayBinaryPlist(int count) {
        int totalObjects = count + 1; // object 0 is the root array; objects 1..count are uint16 ints.
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes("bplist00".getBytes(StandardCharsets.US_ASCII));
        int[] offsets = new int[totalObjects];

        // Object 0: array marker 0xaf + 2-byte count (0x11 + hi + lo) + count * 2-byte refs.
        offsets[0] = out.size();
        out.write(0xaf);
        out.write(0x11);
        out.write((count >>> 8) & 0xff);
        out.write(count & 0xff);
        for (int i = 1; i <= count; i++) {
            out.write((i >>> 8) & 0xff);
            out.write(i & 0xff);
        }

        // Objects 1..count: 2-byte integers (0x11 hi lo).
        for (int i = 1; i <= count; i++) {
            offsets[i] = out.size();
            out.write(0x11);
            out.write((i >>> 8) & 0xff);
            out.write(i & 0xff);
        }

        int offsetTableStart = out.size();
        int offsetSize = 4;
        for (int offset : offsets) {
            out.write((offset >>> 24) & 0xff);
            out.write((offset >>> 16) & 0xff);
            out.write((offset >>> 8) & 0xff);
            out.write(offset & 0xff);
        }
        // 32-byte trailer: 6 unused, offsetSize=4, refSize=2, numObjects, topObject=0, offsetTableStart.
        for (int i = 0; i < 6; i++) out.write(0);
        out.write(offsetSize);
        out.write(2);
        writeU64(out, totalObjects);
        writeU64(out, 0L);
        writeU64(out, offsetTableStart);
        return out.toByteArray();
    }

    private static void writeU64(java.io.ByteArrayOutputStream out, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xff));
        }
    }
}
