package dev.applewatchandroid.bridge;

import android.content.SharedPreferences;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public final class NotificationRelaySettingsTest {

    private static final String BRIDGE_PKG = "dev.applewatchandroid.bridge";

    @Test
    public void perAppAlertLevelGroupingSoundAndBlockedStayStrictlySynchronized() {
        var prefs = new InMemorySharedPreferences();
        var settings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);

        // Default state for any valid package.
        var initial = settings.appPreferences("com.whatsapp");
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_ALL, initial.alertLevel());
        assertEquals(BulletinDistributorCodec.GROUPING_DEFAULT, initial.grouping());
        assertTrue(initial.soundEnabled());
        assertTrue(initial.allowsNotifications());
        assertFalse(initial.deliverQuietly());
        assertTrue(settings.policy().allows("com.whatsapp"));

        // Watch sets Deliver Quietly (level=1): NOT blocked, delivers quietly with lockScreenSetting=1.
        var quietSnap = settings.setAppAlertLevel("com.whatsapp", BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER);
        assertNotNull(quietSnap);
        assertTrue(quietSnap.phoneAllows());
        assertTrue(quietSnap.allowsNotifications());
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, quietSnap.prefs().alertLevel());
        var quiet = settings.appPreferences("com.whatsapp");
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, quiet.alertLevel());
        assertTrue(quiet.allowsNotifications());
        assertTrue(quiet.deliverQuietly());
        assertEquals(1, quiet.lockScreenSetting());
        assertEquals(2, quiet.notificationCenterSetting());
        assertTrue(settings.policy().allows("com.whatsapp"));
        assertFalse(prefs.getStringSet("blocked", Set.of()).contains("com.whatsapp"));

        // Re-enabling via updatePackage(pkg, true) preserves Deliver Quietly (level=1) rather than clobbering to ALL.
        var preservedQuiet = settings.updatePackage("com.whatsapp", true);
        assertNotNull(preservedQuiet);
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, preservedQuiet.alertLevel());

        // Watch sets Off (level=0): MUST add to blocked set so policy & Companion UI stay consistent!
        var offSnap = settings.setAppAlertLevel("com.whatsapp", BulletinDistributorCodec.ALERT_LEVEL_OFF);
        assertNotNull(offSnap);
        assertFalse(offSnap.phoneAllows());
        assertFalse(offSnap.allowsNotifications());
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_OFF, offSnap.prefs().alertLevel());
        var off = settings.appPreferences("com.whatsapp");
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_OFF, off.alertLevel());
        assertFalse(off.allowsNotifications());
        assertEquals(1, off.authorizationStatus());
        assertEquals(1, off.lockScreenSetting());
        assertEquals(1, off.notificationCenterSetting());
        assertFalse(settings.policy().allows("com.whatsapp"));
        assertTrue(prefs.getStringSet("blocked", Set.of()).contains("com.whatsapp"));

        // Re-enabling via legacy update(pkg, true) restores ALERT_LEVEL_ALL and removes from blocked!
        assertTrue(settings.update("com.whatsapp", true));
        var reenabled = settings.appPreferences("com.whatsapp");
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_ALL, reenabled.alertLevel());
        assertTrue(reenabled.allowsNotifications());
        assertTrue(settings.policy().allows("com.whatsapp"));
        assertFalse(prefs.getStringSet("blocked", Set.of()).contains("com.whatsapp"));

        // Disabling via legacy update(pkg, false) sets ALERT_LEVEL_OFF and adds to blocked!
        assertTrue(settings.update("com.whatsapp", false));
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_OFF, settings.appPreferences("com.whatsapp").alertLevel());
        assertTrue(prefs.getStringSet("blocked", Set.of()).contains("com.whatsapp"));

        // Grouping & sound persist independently and update customized set.
        var nonCritSnap = settings.setAppAlertLevel("org.telegram.messenger", BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL);
        assertNotNull(nonCritSnap);
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL, nonCritSnap.prefs().alertLevel());
        var preservedNonCrit = settings.updatePackage("org.telegram.messenger", true);
        assertNotNull(preservedNonCrit);
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL, preservedNonCrit.alertLevel());

        var groupSnap = settings.setAppGrouping("org.telegram.messenger", BulletinDistributorCodec.GROUPING_BY_APP);
        assertNotNull(groupSnap);
        assertEquals(BulletinDistributorCodec.GROUPING_BY_APP, groupSnap.prefs().grouping());
        var soundSnap = settings.setAppSoundEnabled("org.telegram.messenger", false);
        assertNotNull(soundSnap);
        assertFalse(soundSnap.prefs().soundEnabled());
        var tg = settings.appPreferences("org.telegram.messenger");
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NON_CRITICAL, tg.alertLevel());
        assertEquals(BulletinDistributorCodec.GROUPING_BY_APP, tg.grouping());
        assertFalse(tg.soundEnabled());
        assertTrue(settings.policy().allows("org.telegram.messenger"));

        // Reconnect list includes customized/blocked packages and respects maxCount bound.
        List<String> reconnectAll = settings.customizedOrBlockedPackages(10);
        assertTrue(reconnectAll.contains("com.whatsapp"));
        assertTrue(reconnectAll.contains("org.telegram.messenger"));
        assertEquals(1, settings.customizedOrBlockedPackages(1).size());
    }

    @Test
    public void validatesIncomingWatchSettingsSectionIdsFailClosed() {
        var prefs = new InMemorySharedPreferences();
        prefs.edit().putStringSet("applications", Set.of("com.whatsapp", "com.apple.MobileSMS")).commit();
        var settings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);

        // Observed third-party Android package is accepted.
        assertTrue(NotificationRelaySettings.isValidExternalPackageSectionId("com.whatsapp", BRIDGE_PKG));
        assertTrue(settings.isKnownPackageForWatchSettings("com.whatsapp"));

        // Apple system sections, Android system packages, Bridge/Companion, malformed, and unknown packages are rejected.
        for (String rejected : new String[]{
                null,
                "",
                "   ",
                "singleword",
                "com.apple.MobileSMS",
                "COM.APPLE.mobilemail",
                "android",
                "com.android.systemui",
                BRIDGE_PKG,
                NotificationRelaySettings.COMPANION_PACKAGE,
                "com.evil.pkg\nSTOP",
                "com.unknown.uninstalled"
        }) {
            assertFalse("Must reject sectionId=" + rejected, settings.isKnownPackageForWatchSettings(rejected));
        }

        // Invalid enum values are rejected fail-closed.
        assertThrows(IllegalArgumentException.class, () -> settings.setAppAlertLevel("com.whatsapp", -1));
        assertThrows(IllegalArgumentException.class, () -> settings.setAppAlertLevel("com.whatsapp", 4));
        assertThrows(IllegalArgumentException.class, () -> settings.setAppGrouping("com.whatsapp", -1));
        assertThrows(IllegalArgumentException.class, () -> settings.setAppGrouping("com.whatsapp", 3));
        assertThrows(IllegalArgumentException.class, () -> settings.setAppSoundEnabled("bad", false));
    }

    @Test
    public void sectionInfoBuilderPopulatesAllVerifiedFieldsAndRoundTrips() {
        var quietPrefs = new NotificationRelaySettings.AppWatchPreferences(
                BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER,
                BulletinDistributorCodec.GROUPING_BY_APP,
                false);
        var strippedInfo = AppleWatchNotificationListenerService.buildSectionInfo(
                "com.whatsapp", "WhatsApp", true, true, quietPrefs, null, true);

        byte[] encoded = new BulletinDistributorCodec.SetSectionInfoRequest(strippedInfo).encode();
        var decoded = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(encoded).sectionInfo();
        assertEquals("com.whatsapp", decoded.sectionId());
        assertEquals("WhatsApp", decoded.displayName());
        assertTrue(decoded.allowsNotifications());
        assertTrue(decoded.iconsStripped());
        assertNull(decoded.icon());
        assertEquals(Boolean.TRUE, decoded.phoneAllowsNotifications());
        assertEquals(Integer.valueOf(BulletinDistributorCodec.GROUPING_BY_APP), decoded.groupingSetting());
        assertEquals(Integer.valueOf(2), decoded.authorizationStatus());
        assertEquals(Integer.valueOf(2), decoded.phoneAuthorizationStatus());
        assertEquals(Integer.valueOf(1), decoded.lockScreenSetting());
        assertEquals(Integer.valueOf(2), decoded.notificationCenterSetting());

        var disabledPrefs = new NotificationRelaySettings.AppWatchPreferences(
                BulletinDistributorCodec.ALERT_LEVEL_OFF,
                BulletinDistributorCodec.GROUPING_OFF,
                true);
        var disabledInfo = AppleWatchNotificationListenerService.buildSectionInfo(
                "com.whatsapp", "WhatsApp", false, false, disabledPrefs, null, false);
        var decodedDisabled = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(
                new BulletinDistributorCodec.SetSectionInfoRequest(disabledInfo).encode()).sectionInfo();
        assertFalse(decodedDisabled.allowsNotifications());
        assertEquals(Boolean.FALSE, decodedDisabled.phoneAllowsNotifications());
        assertEquals(Integer.valueOf(1), decodedDisabled.authorizationStatus());
        assertEquals(Integer.valueOf(1), decodedDisabled.phoneAuthorizationStatus());
        assertEquals(Integer.valueOf(1), decodedDisabled.lockScreenSetting());
        assertEquals(Integer.valueOf(1), decodedDisabled.notificationCenterSetting());
    }

    @Test
    public void adaptiveFullBleedAndLegacyIconGeometryAreCentered() {
        for (int size : new int[]{258, 234, 216, 196, 172, 100, 88, 66, 58, 55, 48}) {
            int[] bounds = WatchAppIconRenderer.adaptiveLayerBounds(size);
            int width = bounds[2] - bounds[0];
            int height = bounds[3] - bounds[1];
            assertEquals("Square adaptive bounds for " + size, width, height);
            assertTrue("1.5x full-bleed crop for " + size, width >= Math.round(size * 1.49f));
            assertEquals("Exact horizontal centering for " + size, size, bounds[0] + bounds[2]);
            assertEquals("Exact vertical centering for " + size, size, bounds[1] + bounds[3]);
            assertTrue("Negative inset crops 108dp canvas to 72dp square", bounds[0] < 0);
        }

        assertFalse(WatchAppIconRenderer.hasTransparentCorners(new int[]{255, 255, 255, 255}));
        assertTrue(WatchAppIconRenderer.hasTransparentCorners(new int[]{255, 0, 255, 255}));

        int[] squareCentered = WatchAppIconRenderer.legacyCenteredBounds(100, 100, 100);
        assertEquals(8, squareCentered[0]);
        assertEquals(8, squareCentered[1]);
        assertEquals(92, squareCentered[2]);
        assertEquals(92, squareCentered[3]);

        int[] wideCentered = WatchAppIconRenderer.legacyCenteredBounds(100, 200, 100);
        assertEquals(84, wideCentered[2] - wideCentered[0]);
        assertEquals(42, wideCentered[3] - wideCentered[1]);
    }

    @Test
    public void iconSizeCapStepsDownLargeVariantsWithoutThrowingAndUsesPrecomposedFalse() {
        // Simulate an incompressible noisy icon where PNG bytes scale with pixelSize^2 * 1.35.
        List<Integer> attemptedSizes = new ArrayList<>();
        WatchAppIconRenderer.VariantPngEncoder heavyEncoder = size -> {
            attemptedSizes.add(size);
            int simulatedBytes = (int) Math.round(size * size * 1.35);
            byte[] fakePng = new byte[simulatedBytes];
            fakePng[0] = (byte) 0x89;
            fakePng[1] = 'P';
            fakePng[2] = 'N';
            fakePng[3] = 'G';
            return fakePng;
        };

        // 258px (~89.9 KB) and 234px (~73.9 KB) exceed 64 KiB -> steps down to 216px (~63.0 KB <= 64 KiB).
        WatchAppIconRenderer.RenderedIcon ultra = WatchAppIconRenderer.buildAndFitVariants(
                WatchSectionIconProfile.ULTRA_49MM, heavyEncoder);
        assertNotNull(ultra);
        assertEquals(2, ultra.icon().variants().size());
        assertEquals(30, ultra.icon().variants().get(0).format());
        assertEquals(28, ultra.icon().variants().get(1).format());
        for (BulletinDistributorCodec.SectionIconVariant v : ultra.icon().variants()) {
            assertFalse("All variants MUST be precomposed=false for native squircle", v.precomposed());
            assertTrue(v.imageData().length <= BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES);
        }
        assertTrue("Expected initial 258px attempt then step-down through 234px to 216px",
                attemptedSizes.contains(258) && attemptedSizes.contains(234) && attemptedSizes.contains(216));

        // Combined SetSectionInfoRequest MUST encode cleanly within MAX_BYTES.
        byte[] reqBytes = new BulletinDistributorCodec.SetSectionInfoRequest(
                new BulletinDistributorCodec.SectionInfo("com.noisy", "Noisy App", true, ultra.icon())).encode();
        assertTrue(reqBytes.length <= BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES);

        // Even heavier noise (2.0x) steps all the way down through 192 -> 160 without throwing.
        List<Integer> extremeSizes = new ArrayList<>();
        WatchAppIconRenderer.RenderedIcon extreme = WatchAppIconRenderer.buildAndFitVariants(
                WatchSectionIconProfile.ULTRA_49MM,
                size -> {
                    extremeSizes.add(size);
                    return new byte[size * size * 2];
                });
        assertNotNull(extreme);
        assertTrue(extremeSizes.contains(258) && extremeSizes.contains(192) && extremeSizes.contains(160));
        assertTrue(extreme.icon().variants().get(0).imageData().length
                <= BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES);

        // Verify combined total cap triggers step-down across multiple large variants (3 variants x 50KB > 122KB).
        WatchAppIconRenderer.VariantPngEncoder combinedHeavyEncoder = size -> {
            int bytes = size >= 100 ? 55_000 : size >= 58 ? 48_000 : 20_000;
            return new byte[bytes];
        };
        WatchAppIconRenderer.RenderedIcon compact = WatchAppIconRenderer.buildAndFitVariants(
                WatchSectionIconProfile.COMPACT_40_41_42MM, combinedHeavyEncoder);
        assertNotNull(compact);
        byte[] compactReq = new BulletinDistributorCodec.SetSectionInfoRequest(
                new BulletinDistributorCodec.SectionInfo("com.heavy", "Heavy", true, compact.icon())).encode();
        assertTrue(compactReq.length <= BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES);

        // Different Watch profiles produce distinct iconHash values.
        WatchAppIconRenderer.VariantPngEncoder simpleEncoder = size -> new byte[]{1, 2, 3, (byte) size};
        var ultraSimple = WatchAppIconRenderer.buildAndFitVariants(WatchSectionIconProfile.ULTRA_49MM, simpleEncoder);
        var s10Simple = WatchAppIconRenderer.buildAndFitVariants(WatchSectionIconProfile.LARGE_45_46MM, simpleEncoder);
        assertNotNull(ultraSimple);
        assertNotNull(s10Simple);
        assertNotEquals(ultraSimple.iconHash(), s10Simple.iconHash());
    }

    @Test
    public void watchSettingSnapshotSuppressesEchoWhileConcurrentCompanionToggleStillSyncs() {
        var prefs = new InMemorySharedPreferences();
        var watchSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var companionSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var listenerSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";

        // 1. Initial icon+metadata sync ACKed.
        UUID req1 = UUID.randomUUID();
        var initialSnap = listenerSettings.watchSettingSnapshot(pkg);
        String initialHash = AppleWatchNotificationListenerService.sectionStateHash("WhatsApp", initialSnap);
        tracker.onSent(pkg, req1, initialHash, "ultra_49mm:icon1", false, 1_000L);
        assertEquals(pkg, tracker.onAcked(req1));

        // 2. Watch sets Deliver Quietly -> returns immutable snapshot.
        var watchQuietSnap = watchSettings.setAppAlertLevel(pkg, BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER);
        assertNotNull(watchQuietSnap);
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, watchQuietSnap.prefs().alertLevel());
        assertTrue(watchQuietSnap.phoneAllows());
        assertFalse(listenerSettings.hasPhoneMutationAfter(pkg, watchQuietSnap.mutationSeq()));

        // Without any Companion toggle, markWatchObserved suppresses echo cleanly.
        String watchQuietHash = AppleWatchNotificationListenerService.sectionStateHash("WhatsApp", watchQuietSnap);
        tracker.markWatchObserved(pkg, watchQuietHash);
        String liveQuietHash = AppleWatchNotificationListenerService.sectionStateHash(
                "WhatsApp", listenerSettings.watchSettingSnapshot(pkg));
        assertEquals(watchQuietHash, liveQuietHash);
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, liveQuietHash, "ultra_49mm:icon1", 1_500L).decision());

        // 3. Now simulate race: Watch sets grouping=BY_APP, then BEFORE async io task runs,
        //    Companion toggles the app OFF!
        var watchGroupSnap = watchSettings.setAppGrouping(pkg, BulletinDistributorCodec.GROUPING_BY_APP);
        assertNotNull(watchGroupSnap);
        assertNotNull(companionSettings.updatePackage(pkg, false));

        // Immutable Watch snapshot STILL reflects the Watch-applied state (enabled, quiet, BY_APP),
        // NOT the newer Companion OFF toggle!
        assertTrue(watchGroupSnap.phoneAllows());
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER, watchGroupSnap.prefs().alertLevel());
        assertEquals(BulletinDistributorCodec.GROUPING_BY_APP, watchGroupSnap.prefs().grouping());
        assertTrue(listenerSettings.hasPhoneMutationAfter(pkg, watchGroupSnap.mutationSeq()));
        assertFalse(listenerSettings.hasPhoneMutationAfter("org.telegram.messenger", watchGroupSnap.mutationSeq()));

        // Async io task records markWatchObserved using the immutable Watch snapshot.
        tracker.markWatchObserved(pkg,
                AppleWatchNotificationListenerService.sectionStateHash("WhatsApp", watchGroupSnap));

        // Live SharedPreferences now holds Companion's OFF toggle -> MUST still plan SEND_STRIPPED to Watch!
        var liveAfterCompanion = listenerSettings.watchSettingSnapshot(pkg);
        assertFalse(liveAfterCompanion.phoneAllows());
        assertEquals(BulletinDistributorCodec.ALERT_LEVEL_OFF, liveAfterCompanion.prefs().alertLevel());
        String liveOffHash = AppleWatchNotificationListenerService.sectionStateHash("WhatsApp", liveAfterCompanion);
        var plan = tracker.planSync(pkg, liveOffHash, "ultra_49mm:icon1", 2_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED, plan.decision());
        assertTrue(plan.iconsStripped());
    }

    @Test
    public void concurrentUpdatesAcrossInstancesNeverLoseUpdatesOrBreakBlockedInvariant() throws Exception {
        var prefs = new InMemorySharedPreferences(true);
        // Separate NotificationRelaySettings instances over the same SharedPreferences (mirrors main / session / io threads).
        var mainSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var watchSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var groupingSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);
        var readerSettings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);

        final int iterations = 250;
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean writersDone = new AtomicBoolean(false);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            // Thread 1: Companion UI toggling shared pkg + owning distinct blocked packages.
            var t1 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        assertTrue(mainSettings.update("com.shared.app", (i % 2) == 0));
                        String ownedBlocked = "com.owned.blocked" + (i % 10);
                        assertNotNull(mainSettings.updatePackage(ownedBlocked, false));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });

            // Thread 2: Watch alert-level updates on shared pkg + owning distinct quiet packages.
            var t2 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        int level = i % 4;
                        assertNotNull(watchSettings.setAppAlertLevel("com.shared.app", level));
                        String ownedQuiet = "com.owned.quiet" + (i % 10);
                        assertNotNull(watchSettings.setAppAlertLevel(
                                ownedQuiet, BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });

            // Thread 3: Watch grouping & sound updates on shared pkg + owning distinct customized packages.
            var t3 = pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        int grouping = i % 3;
                        assertNotNull(groupingSettings.setAppGrouping("com.shared.app", grouping));
                        assertNotNull(groupingSettings.setAppSoundEnabled("com.shared.app", (i % 2) == 0));
                        String ownedGrouped = "com.owned.group" + (i % 10);
                        assertNotNull(groupingSettings.setAppGrouping(
                                ownedGrouped, BulletinDistributorCodec.GROUPING_BY_APP));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });

            // Thread 4: Concurrent reader verifying atomic blocked <-> alertLevel == 0 invariant on every snapshot.
            var t4 = pool.submit(() -> {
                try {
                    start.await();
                    while (!writersDone.get() && failure.get() == null) {
                        var snap = readerSettings.watchSettingSnapshot("com.shared.app");
                        boolean allows = snap.phoneAllows();
                        boolean alertAllows = snap.prefs().alertLevel() != BulletinDistributorCodec.ALERT_LEVEL_OFF;
                        assertEquals("phoneAllows and alertLevel != OFF must stay atomically synchronized",
                                allows, alertAllows);
                        readerSettings.customizedOrBlockedPackages(32);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });

            start.countDown();
            t1.get(30, TimeUnit.SECONDS);
            t2.get(30, TimeUnit.SECONDS);
            t3.get(30, TimeUnit.SECONDS);
            writersDone.set(true);
            t4.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        if (failure.get() != null) {
            throw new AssertionError("Concurrent settings test failed", failure.get());
        }

        // Verify zero lost updates across all distinct packages in shared "blocked" and "customized_apps" sets.
        Set<String> blocked = prefs.getStringSet("blocked", Set.of());
        Set<String> customized = prefs.getStringSet("customized_apps", Set.of());
        for (int i = 0; i < 10; i++) {
            String ownedBlocked = "com.owned.blocked" + i;
            assertTrue("Lost blocked entry " + ownedBlocked, blocked.contains(ownedBlocked));
            assertEquals(BulletinDistributorCodec.ALERT_LEVEL_OFF,
                    readerSettings.appPreferences(ownedBlocked).alertLevel());
            assertTrue("Lost customized entry " + ownedBlocked, customized.contains(ownedBlocked));

            String ownedQuiet = "com.owned.quiet" + i;
            assertFalse(blocked.contains(ownedQuiet));
            assertEquals(BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER,
                    readerSettings.appPreferences(ownedQuiet).alertLevel());
            assertTrue("Lost customized entry " + ownedQuiet, customized.contains(ownedQuiet));

            String ownedGrouped = "com.owned.group" + i;
            assertEquals(BulletinDistributorCodec.GROUPING_BY_APP,
                    readerSettings.appPreferences(ownedGrouped).grouping());
            assertTrue("Lost customized entry " + ownedGrouped, customized.contains(ownedGrouped));
        }

        // Final blocked <-> alertLevel == 0 consistency on the heavily contended shared package.
        var finalShared = readerSettings.appPreferences("com.shared.app");
        assertEquals(blocked.contains("com.shared.app"),
                finalShared.alertLevel() == BulletinDistributorCodec.ALERT_LEVEL_OFF);
        assertEquals(finalShared.isCustomized(), customized.contains("com.shared.app"));
    }

    @Test
    public void screenOnModeSupportsThreeModesAndPreservesLegacyOnlyWhenScreenOffCompat() {
        var prefs = new InMemorySharedPreferences();
        var settings = new NotificationRelaySettings(null, prefs, BRIDGE_PKG);

        // Fresh default is ALWAYS.
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, settings.screenOnMode());
        assertFalse(settings.policy().onlyWhenScreenOff());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, settings.policy().screenOnMode());

        // Legacy preference with only "only_when_screen_off = true" maps cleanly to SKIP.
        prefs.edit().putBoolean("only_when_screen_off", true).commit();
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, settings.screenOnMode());
        assertTrue(settings.policy().onlyWhenScreenOff());
        assertFalse(settings.policy().allows("com.whatsapp", true));
        assertTrue(settings.policy().allows("com.whatsapp", false));

        // Explicit DELIVER_QUIETLY persists code 1 and clears legacy boolean to false.
        assertTrue(settings.updateScreenOnMode(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY));
        assertEquals(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, settings.screenOnMode());
        assertEquals(1, prefs.getInt("screen_on_mode", -1));
        assertFalse(prefs.getBoolean("only_when_screen_off", true));
        assertTrue(settings.policy().allows("com.whatsapp", true));
        assertTrue(settings.policy().shouldDeliverQuietlyWhenUnlocked(true));
        assertFalse(settings.policy().shouldDeliverQuietlyWhenUnlocked(false));

        // Explicit SKIP via int code sets both int=2 and legacy boolean=true.
        assertTrue(settings.updateScreenOnMode(2));
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, settings.screenOnMode());
        assertTrue(prefs.getBoolean("only_when_screen_off", false));
        assertTrue(settings.policy().onlyWhenScreenOff());

        // Legacy boolean writer updateOnlyWhenScreenOff(false) resets both keys to ALWAYS.
        assertTrue(settings.updateOnlyWhenScreenOff(false));
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, settings.screenOnMode());
        assertEquals(0, prefs.getInt("screen_on_mode", -1));
        assertFalse(prefs.getBoolean("only_when_screen_off", true));

        // Legacy boolean writer updateOnlyWhenScreenOff(true) sets both keys to SKIP.
        assertTrue(settings.updateOnlyWhenScreenOff(true));
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, settings.screenOnMode());
        assertEquals(2, prefs.getInt("screen_on_mode", -1));

        // Invalid codes fail closed.
        assertThrows(IllegalArgumentException.class, () -> settings.updateScreenOnMode(-1));
        assertThrows(IllegalArgumentException.class, () -> settings.updateScreenOnMode(3));
        assertThrows(IllegalArgumentException.class,
                () -> settings.updateScreenOnMode((NotificationRelayPolicy.ScreenOnMode) null));
    }

    /** Minimal pure-JVM SharedPreferences fake for fast unit testing without Robolectric. */
    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();
        private final boolean yieldOnAccess;

        InMemorySharedPreferences() {
            this(false);
        }

        InMemorySharedPreferences(boolean yieldOnAccess) {
            this.yieldOnAccess = yieldOnAccess;
        }

        @Override public synchronized Map<String, ?> getAll() { return new HashMap<>(values); }
        @Override public synchronized String getString(String key, String defValue) {
            return values.get(key) instanceof String s ? s : defValue;
        }
        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Set<String> result;
            synchronized (this) {
                result = values.get(key) instanceof Set<?> set ? new HashSet<>((Set<String>) set) : defValues;
            }
            if (yieldOnAccess) Thread.yield();
            return result;
        }
        @Override public synchronized int getInt(String key, int defValue) {
            return values.get(key) instanceof Integer i ? i : defValue;
        }
        @Override public synchronized long getLong(String key, long defValue) {
            return values.get(key) instanceof Long l ? l : defValue;
        }
        @Override public synchronized float getFloat(String key, float defValue) {
            return values.get(key) instanceof Float f ? f : defValue;
        }
        @Override public synchronized boolean getBoolean(String key, boolean defValue) {
            return values.get(key) instanceof Boolean b ? b : defValue;
        }
        @Override public synchronized boolean contains(String key) { return values.containsKey(key); }
        @Override public Editor edit() { return new InMemoryEditor(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }

        private final class InMemoryEditor implements Editor {
            private final Map<String, Object> staged = new HashMap<>();
            private final Set<String> removals = new HashSet<>();
            private boolean clearAll;

            @Override public Editor putString(String key, String value) { staged.put(key, value); return this; }
            @Override public Editor putStringSet(String key, Set<String> v) {
                staged.put(key, v == null ? null : new HashSet<>(v));
                return this;
            }
            @Override public Editor putInt(String key, int value) { staged.put(key, value); return this; }
            @Override public Editor putLong(String key, long value) { staged.put(key, value); return this; }
            @Override public Editor putFloat(String key, float value) { staged.put(key, value); return this; }
            @Override public Editor putBoolean(String key, boolean value) { staged.put(key, value); return this; }
            @Override public Editor remove(String key) { removals.add(key); return this; }
            @Override public Editor clear() { clearAll = true; return this; }
            @Override public boolean commit() { apply(); return true; }
            @Override public void apply() {
                if (yieldOnAccess) Thread.yield();
                synchronized (InMemorySharedPreferences.this) {
                    if (clearAll) values.clear();
                    for (String key : removals) values.remove(key);
                    for (Map.Entry<String, Object> e : staged.entrySet()) {
                        if (e.getValue() == null) values.remove(e.getKey());
                        else values.put(e.getKey(), e.getValue());
                    }
                }
            }
        }
    }
}
