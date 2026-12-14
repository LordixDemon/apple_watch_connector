package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class SectionInfoAndIconProfileTest {

    // --- SectionInfoSyncTrackerTest ---

    @Test
    public void ackGatingNeverCommitsOnEnqueueAndReleasesHeldBulletinOnAck() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";
        String stateHash = "WhatsApp\0true\0true\02\00\0true";
        String iconHash = "ultra_49mm:abc123";

        // Initial plan requests full SectionInfo with icons.
        var plan = tracker.planSync(pkg, stateHash, iconHash, 1_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL, plan.decision());
        assertFalse(plan.iconsStripped());
        assertTrue(plan.shouldSend());

        UUID reqId = UUID.randomUUID();
        tracker.onSent(pkg, reqId, stateHash, iconHash, false, 1_000L);

        // Enqueue MUST NOT update acked hashes.
        assertNull(tracker.ackedStateHash(pkg));
        assertNull(tracker.ackedIconHash(pkg));
        assertTrue(tracker.isTrackedRequest(reqId));
        assertTrue(tracker.isInFlight(pkg));
        assertEquals(SectionInfoSyncTracker.SyncDecision.IN_FLIGHT,
                tracker.planSync(pkg, stateHash, iconHash, 1_100L).decision());

        // Class-D vs Class-C race hold: bulletin waits up to 1500ms while initial sync is in flight.
        assertTrue(tracker.shouldHoldBulletin(pkg, 1_000L));
        assertEquals(1_500L, tracker.holdRemainingMs(pkg, 1_000L));
        assertTrue(tracker.shouldHoldBulletin(pkg, 2_000L));
        assertEquals(500L, tracker.holdRemainingMs(pkg, 2_000L));

        // On APP_ACK_RECEIVED: hashes commit and bulletin releases immediately!
        assertEquals(pkg, tracker.onAcked(reqId));
        assertEquals(stateHash, tracker.ackedStateHash(pkg));
        assertEquals(iconHash, tracker.ackedIconHash(pkg));
        assertFalse(tracker.isInFlight(pkg));
        assertFalse(tracker.shouldHoldBulletin(pkg, 1_100L));
        assertEquals(0L, tracker.holdRemainingMs(pkg, 1_100L));
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, stateHash, iconHash, 1_100L).decision());
    }

    @Test
    public void holdDeadlineExpiresAt1500msAndDoesNotStallBulletins() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "org.telegram.messenger";
        UUID reqId = UUID.randomUUID();

        tracker.onSent(pkg, reqId, "state1", "icon1", false, 10_000L);
        assertTrue(tracker.shouldHoldBulletin(pkg, 11_499L));
        assertEquals(1L, tracker.holdRemainingMs(pkg, 11_499L));

        // Exactly at 1500ms deadline, hold expires even while SectionInfo is still in-flight.
        assertFalse(tracker.shouldHoldBulletin(pkg, 11_500L));
        assertEquals(0L, tracker.holdRemainingMs(pkg, 11_500L));
        assertTrue(tracker.isInFlight(pkg));

        // Late ACK still commits cleanly.
        assertEquals(pkg, tracker.onAcked(reqId));
        assertEquals("state1", tracker.ackedStateHash(pkg));
        assertEquals("icon1", tracker.ackedIconHash(pkg));
    }

    @Test
    public void subsequentMetadataChangeUsesIconsStrippedAndDoesNotHoldBulletins() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";
        UUID req1 = UUID.randomUUID();

        tracker.onSent(pkg, req1, "state-allow", "ultra_49mm:icon1", false, 1_000L);
        assertEquals(pkg, tracker.onAcked(req1));

        // Metadata changes (e.g. Deliver Quietly or Off or Grouping) with same iconHash -> SEND_STRIPPED!
        var strippedPlan = tracker.planSync(pkg, "state-quiet", "ultra_49mm:icon1", 2_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED, strippedPlan.decision());
        assertTrue(strippedPlan.iconsStripped());
        assertTrue(strippedPlan.shouldSend());

        UUID req2 = UUID.randomUUID();
        tracker.onSent(pkg, req2, "state-quiet", "ultra_49mm:icon1", true, 2_000L);
        // Already ACKed in this epoch -> never hold bulletins for metadata tweaks.
        assertFalse(tracker.shouldHoldBulletin(pkg, 2_000L));

        assertEquals(pkg, tracker.onAcked(req2));
        assertEquals("state-quiet", tracker.ackedStateHash(pkg));
        // Original ackedIconHash MUST be preserved across stripped metadata updates!
        assertEquals("ultra_49mm:icon1", tracker.ackedIconHash(pkg));

        // A third metadata change still strips icons.
        var thirdPlan = tracker.planSync(pkg, "state-off", "ultra_49mm:icon1", 3_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED, thirdPlan.decision());
        assertTrue(thirdPlan.iconsStripped());

        // If the app icon changes (app update or watch profile change), send full icons again.
        var updatedIconPlan = tracker.planSync(pkg, "state-quiet", "large_45_46mm:icon2", 4_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL, updatedIconPlan.decision());
        assertFalse(updatedIconPlan.iconsStripped());
    }

    @Test
    public void failureReleasesHoldImmediatelyAndBacksOffUpToMaxAttempts() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.signal";
        String state = "state-v1";
        String icon = "icon-v1";

        long now = 10_000L;
        long[] expectedDelays = {2_000L, 5_000L, 15_000L};

        for (int attempt = 1; attempt <= SectionInfoSyncTracker.MAX_ATTEMPTS; attempt++) {
            var plan = tracker.planSync(pkg, state, icon, now);
            assertEquals("Attempt " + attempt, SectionInfoSyncTracker.SyncDecision.SEND_FULL, plan.decision());
            UUID req = UUID.randomUUID();
            tracker.onSent(pkg, req, state, icon, false, now);
            assertTrue(tracker.shouldHoldBulletin(pkg, now));

            // Failure releases held bulletin immediately.
            assertEquals(pkg, tracker.onFailed(req, now + 100L));
            assertFalse(tracker.shouldHoldBulletin(pkg, now + 100L));
            assertEquals(attempt, tracker.attempts(pkg));
            assertNull(tracker.ackedStateHash(pkg));

            if (attempt < SectionInfoSyncTracker.MAX_ATTEMPTS) {
                long delay = expectedDelays[attempt - 1];
                var backoff = tracker.planSync(pkg, state, icon, now + 100L);
                assertEquals(SectionInfoSyncTracker.SyncDecision.RETRY_BACKOFF, backoff.decision());
                assertEquals(delay, backoff.retryDelayMs());
                assertEquals(delay, tracker.nextRetryDelayMs(now + 100L));
                assertTrue(tracker.duePendingSyncs(now + 100L + delay - 1L).isEmpty());
                assertEquals(List.of(pkg), tracker.duePendingSyncs(now + 100L + delay));
                now = now + 100L + delay;
            } else {
                var exhausted = tracker.planSync(pkg, state, icon, now + 100_000L);
                assertEquals(SectionInfoSyncTracker.SyncDecision.EXHAUSTED, exhausted.decision());
                assertFalse(exhausted.shouldSend());
                assertTrue(tracker.duePendingSyncs(now + 100_000L).isEmpty());
            }
        }

        // Manual retry reset restores sending ability immediately.
        tracker.clearRetries();
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL,
                tracker.planSync(pkg, state, icon, now + 200L).decision());
        assertEquals(List.of(pkg), tracker.duePendingSyncs(now + 200L));
    }

    @Test
    public void watchEchoSuppressionPreventsEchoAndDetachesStaleInFlight() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";

        // 1. Initial full sync ACKed.
        UUID req1 = UUID.randomUUID();
        tracker.onSent(pkg, req1, "state-all", "icon1", false, 1_000L);
        tracker.onAcked(req1);

        // 2. Phone starts sending state-off, but before ACK arrives, Watch sends Deliver Quietly!
        UUID staleReq = UUID.randomUUID();
        tracker.onSent(pkg, staleReq, "state-off", "icon1", true, 2_000L);

        tracker.markWatchObserved(pkg, "state-quiet");

        // Stale ACK MUST NOT clobber Watch-observed state-quiet.
        assertNull(tracker.onAcked(staleReq));
        assertEquals("state-quiet", tracker.ackedStateHash(pkg));
        assertEquals("icon1", tracker.ackedIconHash(pkg));

        // Reconciling the exact Watch-applied state produces UP_TO_DATE (no echo back to Watch!).
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, "state-quiet", "icon1", 2_500L).decision());
    }

    @Test
    public void invalidateAndEpochResetForceFreshFullSync() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.gmail";
        UUID req1 = UUID.randomUUID();

        tracker.onSent(pkg, req1, "state1", "icon1", false, 1_000L);
        tracker.onAcked(req1);
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, "state1", "icon1", 1_500L).decision());

        // Watch RemoveSection clears this section -> full icon re-sync required.
        tracker.invalidate(pkg);
        var afterRemove = tracker.planSync(pkg, "state1", "icon1", 2_000L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL, afterRemove.decision());
        assertFalse(afterRemove.iconsStripped());

        UUID req2 = UUID.randomUUID();
        tracker.onSent(pkg, req2, "state1", "icon1", false, 2_000L);
        tracker.onAcked(req2);
        tracker.onSectionInfoResponseObserved(2_100L);
        assertEquals(1, tracker.sectionInfoResponsesObserved());
        assertEquals(2_100L, tracker.lastSectionInfoResponseAtMs());

        // Epoch reset clears everything.
        tracker.reset();
        assertEquals(0, tracker.trackedSectionCount());
        assertEquals(0, tracker.inFlightCount());
        assertEquals(0, tracker.sectionInfoResponsesObserved());
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL,
                tracker.planSync(pkg, "state1", "icon1", 3_000L).decision());
    }

    @Test
    public void evictsOldestIdleSectionAtCapacityBound() {
        var tracker = new SectionInfoSyncTracker(2);
        UUID r1 = UUID.randomUUID();
        UUID r2 = UUID.randomUUID();
        tracker.onSent("com.one", r1, "s1", "i1", false, 100L);
        tracker.onAcked(r1);
        tracker.onSent("com.two", r2, "s2", "i2", false, 200L); // still in-flight!

        UUID r3 = UUID.randomUUID();
        tracker.onSent("com.three", r3, "s3", "i3", false, 300L);

        assertEquals(2, tracker.trackedSectionCount());
        // Idle com.one was evicted while in-flight com.two remained tracked.
        assertNull(tracker.ackedStateHash("com.one"));
        assertTrue(tracker.isTrackedRequest(r2));
        assertTrue(tracker.isTrackedRequest(r3));
    }

    @Test
    public void reDirtyWhileInFlightSurvivesAckAndDispatchesStrippedUpdate() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";

        // 1. Initial full SectionInfo is sent and in-flight.
        UUID req1 = UUID.randomUUID();
        tracker.onSent(pkg, req1, "state-allow", "ultra_49mm:icon1", false, 1_000L);
        assertTrue(tracker.duePendingSyncs(1_050L).isEmpty());

        // 2. While req1 is in-flight, user toggles app setting -> markPendingSync(pkg).
        tracker.markPendingSync(pkg);
        // Still in-flight, so not due yet.
        assertTrue(tracker.duePendingSyncs(1_100L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(1_100L));

        // 3. req1 ACKs: MUST preserve pending sync for pkg!
        assertEquals(pkg, tracker.onAcked(req1));
        assertEquals("state-allow", tracker.ackedStateHash(pkg));
        assertEquals("ultra_49mm:icon1", tracker.ackedIconHash(pkg));
        assertEquals(List.of(pkg), tracker.duePendingSyncs(1_200L));
        assertEquals(0L, tracker.nextRetryDelayMs(1_200L));

        // 4. Subsequent flush plans SEND_STRIPPED for the newer state without re-uploading icons.
        var plan = tracker.planSync(pkg, "state-off", "ultra_49mm:icon1", 1_200L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED, plan.decision());
        assertTrue(plan.iconsStripped());
        assertTrue(plan.shouldSend());

        UUID req2 = UUID.randomUUID();
        tracker.onSent(pkg, req2, "state-off", "ultra_49mm:icon1", true, 1_200L);
        assertTrue(tracker.duePendingSyncs(1_250L).isEmpty());
        assertEquals(pkg, tracker.onAcked(req2));
        assertTrue(tracker.duePendingSyncs(1_300L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(1_300L));

        // 5. If re-dirtied while in-flight but state reverts to ACKed value, planSync clears pending cleanly.
        UUID req3 = UUID.randomUUID();
        tracker.onSent(pkg, req3, "state-quiet", "ultra_49mm:icon1", true, 2_000L);
        tracker.markPendingSync(pkg);
        assertEquals(pkg, tracker.onAcked(req3));
        assertEquals(List.of(pkg), tracker.duePendingSyncs(2_100L));
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, "state-quiet", "ultra_49mm:icon1", 2_100L).decision());
        assertTrue(tracker.duePendingSyncs(2_100L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(2_100L));
    }

    @Test
    public void explicitPendingSyncAfterExhaustionSchedulesImmediatelyOnNewState() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.signal";
        long now = 10_000L;

        // Exhaust all MAX_ATTEMPTS on old state.
        for (int attempt = 0; attempt < SectionInfoSyncTracker.MAX_ATTEMPTS; attempt++) {
            assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL,
                    tracker.planSync(pkg, "state-old", "icon1", now).decision());
            UUID req = UUID.randomUUID();
            tracker.onSent(pkg, req, "state-old", "icon1", false, now);
            assertEquals(pkg, tracker.onFailed(req, now + 100L));
            now += 40_000L;
        }
        assertEquals(SectionInfoSyncTracker.SyncDecision.EXHAUSTED,
                tracker.planSync(pkg, "state-old", "icon1", now).decision());
        assertTrue(tracker.duePendingSyncs(now).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(now));

        // User toggles setting -> markPendingSync(pkg) MUST wake immediately even though old state was EXHAUSTED.
        tracker.markPendingSync(pkg);
        assertEquals(List.of(pkg), tracker.duePendingSyncs(now));
        assertEquals(0L, tracker.nextRetryDelayMs(now));

        // planSync with the NEW desired state grants a fresh retry budget immediately.
        var freshPlan = tracker.planSync(pkg, "state-new", "icon1", now);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL, freshPlan.decision());
        assertEquals(0, tracker.attempts(pkg));
        assertTrue(freshPlan.shouldSend());

        // Exhaust again on state-new, then re-mark with UNCHANGED state: must resolve to EXHAUSTED and stop spinning.
        for (int attempt = 0; attempt < SectionInfoSyncTracker.MAX_ATTEMPTS; attempt++) {
            UUID req = UUID.randomUUID();
            tracker.onSent(pkg, req, "state-new", "icon1", false, now);
            tracker.onFailed(req, now + 100L);
            now += 40_000L;
        }
        tracker.markPendingSync(pkg);
        assertEquals(List.of(pkg), tracker.duePendingSyncs(now));
        assertEquals(SectionInfoSyncTracker.SyncDecision.EXHAUSTED,
                tracker.planSync(pkg, "state-new", "icon1", now).decision());
        assertTrue(tracker.duePendingSyncs(now).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(now));
    }

    @Test
    public void explicitPendingSyncDuringBackoffDispatchesImmediatelyOnNewState() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "org.telegram.messenger";

        // First attempt fails at t=1_100 -> enters 2,000ms backoff until t=3_100.
        UUID req1 = UUID.randomUUID();
        tracker.onSent(pkg, req1, "state-old", "icon1", false, 1_000L);
        assertEquals(pkg, tracker.onFailed(req1, 1_100L));
        assertTrue(tracker.duePendingSyncs(1_200L).isEmpty());
        assertEquals(1_900L, tracker.nextRetryDelayMs(1_200L));
        assertEquals(SectionInfoSyncTracker.SyncDecision.RETRY_BACKOFF,
                tracker.planSync(pkg, "state-old", "icon1", 1_200L).decision());

        // User toggles setting during stale backoff -> MUST become due immediately without waiting 1_900ms!
        tracker.markPendingSync(pkg);
        assertEquals(List.of(pkg), tracker.duePendingSyncs(1_200L));
        assertEquals(0L, tracker.nextRetryDelayMs(1_200L));

        var immediatePlan = tracker.planSync(pkg, "state-new", "icon1", 1_200L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL, immediatePlan.decision());
        assertEquals(0L, immediatePlan.retryDelayMs());
        assertEquals(0, tracker.attempts(pkg));

        // If marked pending during backoff but desired state did NOT change, clear explicit flag and keep backoff.
        UUID req2 = UUID.randomUUID();
        tracker.onSent(pkg, req2, "state-new", "icon1", false, 1_200L);
        assertEquals(pkg, tracker.onFailed(req2, 1_300L));
        tracker.markPendingSync(pkg);
        assertEquals(List.of(pkg), tracker.duePendingSyncs(1_400L));
        var stillBackedOff = tracker.planSync(pkg, "state-new", "icon1", 1_400L);
        assertEquals(SectionInfoSyncTracker.SyncDecision.RETRY_BACKOFF, stillBackedOff.decision());
        assertEquals(1_900L, stillBackedOff.retryDelayMs());
        assertTrue(tracker.duePendingSyncs(1_400L).isEmpty());
        assertEquals(1_900L, tracker.nextRetryDelayMs(1_400L));
        // Still retries automatically when backoff expires at t=3_300.
        assertEquals(List.of(pkg), tracker.duePendingSyncs(3_300L));
    }

    @Test
    public void onFailedWithoutRetryClearsInFlightWithoutPollingPendingOrBackoff() {
        var tracker = new SectionInfoSyncTracker();
        String synthetic = "dev.applewatchandroid.companion.apple_watch_companion";
        UUID req = UUID.randomUUID();

        tracker.onSent(synthetic, req, "test-state", "test-icon", false, 5_000L);
        assertTrue(tracker.isInFlight(synthetic));

        assertEquals(synthetic, tracker.onFailedWithoutRetry(req));
        assertFalse(tracker.isInFlight(synthetic));
        assertFalse(tracker.isTrackedRequest(req));
        assertEquals(0, tracker.attempts(synthetic));
        assertTrue(tracker.duePendingSyncs(5_000L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(5_000L));
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_FULL,
                tracker.planSync(synthetic, "test-state", "test-icon", 5_000L).decision());
    }

    @Test
    public void revertingToAckedStateAfterFailureClearsStaleBackoffAndPreventsSpin() {
        var tracker = new SectionInfoSyncTracker();
        String pkg = "com.whatsapp";

        // 1. Initial full SectionInfo is sent and ACKed.
        UUID req1 = UUID.randomUUID();
        tracker.onSent(pkg, req1, "state-allow", "icon1", false, 1_000L);
        assertEquals(pkg, tracker.onAcked(req1));

        // 2. Subsequent metadata update fails and enters 2,000ms backoff until t=4_100.
        UUID req2 = UUID.randomUUID();
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED,
                tracker.planSync(pkg, "state-off", "icon1", 2_000L).decision());
        tracker.onSent(pkg, req2, "state-off", "icon1", true, 2_000L);
        assertEquals(pkg, tracker.onFailed(req2, 2_100L));
        assertEquals(1, tracker.attempts(pkg));
        assertEquals(2_000L, tracker.nextRetryDelayMs(2_100L));

        // 3. User reverts back to the already-ACKed state -> UP_TO_DATE must clear stale failure state.
        tracker.markPendingSync(pkg);
        assertEquals(List.of(pkg), tracker.duePendingSyncs(2_200L));
        assertEquals(SectionInfoSyncTracker.SyncDecision.UP_TO_DATE,
                tracker.planSync(pkg, "state-allow", "icon1", 2_200L).decision());
        assertEquals(0, tracker.attempts(pkg));
        assertTrue(tracker.duePendingSyncs(2_200L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(2_200L));

        // Even past the old nextRetryAtMs (4_100L), neither duePendingSyncs nor nextRetryDelayMs wakes/spins.
        assertTrue(tracker.duePendingSyncs(10_000L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(10_000L));

        // Re-requesting the previously failed state gets a fresh retry budget (not stale RETRY_BACKOFF).
        assertEquals(SectionInfoSyncTracker.SyncDecision.SEND_STRIPPED,
                tracker.planSync(pkg, "state-off", "icon1", 2_300L).decision());
    }

    @Test
    public void capacityCappedPendingSyncsNeverDivergeBetweenDueAndNextRetryDelay() {
        var tracker = new SectionInfoSyncTracker(2);

        // Fill pendingSectionSyncs to maxSections=2 before any entries are created.
        tracker.markPendingSync("com.one");
        tracker.markPendingSync("com.two");
        assertEquals(List.of("com.one", "com.two"), tracker.duePendingSyncs(1_000L));
        assertEquals(0L, tracker.nextRetryDelayMs(1_000L));

        // Fail a 3rd tracked section: tracked in entries with backoff until t=3_100,
        // but NOT added to pendingSectionSyncs because pendingSectionSyncs is at capacity.
        UUID req3 = UUID.randomUUID();
        tracker.onSent("com.three", req3, "s3", "i3", false, 1_000L);
        assertEquals("com.three", tracker.onFailed(req3, 1_100L));
        assertEquals(1, tracker.attempts("com.three"));

        // Drain com.one (ACKed), touch com.three so com.one is LRU, then send & fail com.two (backoff until t=4_000).
        UUID req1 = UUID.randomUUID();
        tracker.onSent("com.one", req1, "s1", "i1", false, 1_200L);
        assertEquals("com.one", tracker.onAcked(req1));
        assertEquals(SectionInfoSyncTracker.SyncDecision.RETRY_BACKOFF,
                tracker.planSync("com.three", "s3", "i3", 1_300L).decision());

        UUID req2 = UUID.randomUUID();
        tracker.onSent("com.two", req2, "s2", "i2", false, 1_400L);
        // com.one was evicted while com.three remained tracked with attempts=1, nextRetryAtMs=3_100.
        assertEquals(1, tracker.attempts("com.three"));
        // While com.two is in-flight, pendingSectionSyncs is empty: must never return 0L even past t=3_100.
        assertTrue(tracker.duePendingSyncs(3_500L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(3_500L));

        // com.two fails at t=2_000 (backoff until t=4_000) and IS queued in pendingSectionSyncs.
        assertEquals("com.two", tracker.onFailed(req2, 2_000L));
        for (long t : new long[]{2_500L, 3_100L, 3_500L, 3_999L}) {
            assertTrue("Expected no due pending sync at t=" + t, tracker.duePendingSyncs(t).isEmpty());
            long delay = tracker.nextRetryDelayMs(t);
            assertEquals("Expected exact delay until com.two retry at t=" + t, 4_000L - t, delay);
            assertTrue("nextRetryDelayMs must be > 0 whenever duePendingSyncs is empty", delay > 0L);
        }
        assertEquals(List.of("com.two"), tracker.duePendingSyncs(4_000L));
        assertEquals(0L, tracker.nextRetryDelayMs(4_000L));

        // Once com.two ACKs, pendingSectionSyncs is empty even though com.three still has attempts=1 in entries.
        UUID req2b = UUID.randomUUID();
        tracker.onSent("com.two", req2b, "s2", "i2", false, 4_000L);
        assertEquals("com.two", tracker.onAcked(req2b));
        assertEquals(1, tracker.attempts("com.three"));
        assertTrue(tracker.duePendingSyncs(5_000L).isEmpty());
        assertEquals(Long.MAX_VALUE, tracker.nextRetryDelayMs(5_000L));
    }

    // --- WatchSectionIconProfileTest ---

    @Test
    public void maps49mmUltraAndDefaultFallback() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(30, 258),
                new WatchSectionIconProfile.VariantSpec(28, 66));

        for (String model : List.of("Watch6,18", "Watch7,5", "Watch7,12")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.ULTRA_49MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }

        // Null, blank, and unknown values fall back to Ultra 49mm (NRDeviceSize=7).
        for (String fallback : new String[]{null, "", "   ", "Watch99,1", "iPhone18,1"}) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(fallback);
            assertEquals(WatchSectionIconProfile.ULTRA_49MM, profile);
            assertEquals(expected, profile.variants());
            assertFalse(profile.precomposed());
        }
    }

    @Test
    public void maps45And46mmModels() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(23, 234),
                new WatchSectionIconProfile.VariantSpec(21, 66));

        for (String model : List.of(
                "Watch6,7", "Watch6,9", "Watch6,15", "Watch6,17",
                "Watch7,2", "Watch7,4", "Watch7,9", "Watch7,11", "Watch7,18", "Watch7,20")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LARGE_45_46MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void maps44mmModels() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(16, 216),
                new WatchSectionIconProfile.VariantSpec(19, 58));

        for (String model : List.of(
                "Watch4,2", "Watch4,4",
                "Watch5,2", "Watch5,4", "Watch5,10", "Watch5,12",
                "Watch6,2", "Watch6,4", "Watch6,11", "Watch6,13",
                "Watch7,14", "Watch7,16")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.MEDIUM_44MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void maps40To42mmSeries4Through11Models() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(9, 100),
                new WatchSectionIconProfile.VariantSpec(13, 58),
                new WatchSectionIconProfile.VariantSpec(19, 58));

        for (String model : List.of(
                "Watch4,1", "Watch4,3",
                "Watch5,1", "Watch5,3", "Watch5,9", "Watch5,11",
                "Watch6,1", "Watch6,3", "Watch6,6", "Watch6,8",
                "Watch6,10", "Watch6,12", "Watch6,14", "Watch6,16",
                "Watch7,1", "Watch7,3", "Watch7,8", "Watch7,10",
                "Watch7,13", "Watch7,15", "Watch7,17", "Watch7,19")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.COMPACT_40_41_42MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void mapsLegacy42mmAnd38mmSeries0Through3Models() {
        List<WatchSectionIconProfile.VariantSpec> expected42 = List.of(
                new WatchSectionIconProfile.VariantSpec(5, 196),
                new WatchSectionIconProfile.VariantSpec(9, 88),
                new WatchSectionIconProfile.VariantSpec(13, 55));
        for (String model : List.of("Watch1,2", "Watch2,4", "Watch2,7", "Watch3,2", "Watch3,4")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LEGACY_42MM, profile);
            assertEquals(model, expected42, profile.variants());
            assertFalse(model, profile.precomposed());
        }

        List<WatchSectionIconProfile.VariantSpec> expected38 = List.of(
                new WatchSectionIconProfile.VariantSpec(3, 172),
                new WatchSectionIconProfile.VariantSpec(11, 48));
        for (String model : List.of("Watch1,1", "Watch2,3", "Watch2,6", "Watch3,1", "Watch3,3")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LEGACY_38MM, profile);
            assertEquals(model, expected38, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void lookupIsCaseAndWhitespaceInsensitiveAndProfileIdsAreUnique() {
        assertEquals(WatchSectionIconProfile.LARGE_45_46MM, WatchSectionIconProfile.forProductType("  watch7,9 \t"));
        assertEquals(WatchSectionIconProfile.LEGACY_38MM, WatchSectionIconProfile.forProductType("WATCH1,1"));
        assertEquals(WatchSectionIconProfile.MEDIUM_44MM, WatchSectionIconProfile.forProductType(" Watch5,10 "));

        List<WatchSectionIconProfile> all = List.of(
                WatchSectionIconProfile.ULTRA_49MM,
                WatchSectionIconProfile.LARGE_45_46MM,
                WatchSectionIconProfile.MEDIUM_44MM,
                WatchSectionIconProfile.COMPACT_40_41_42MM,
                WatchSectionIconProfile.LEGACY_42MM,
                WatchSectionIconProfile.LEGACY_38MM);
        Set<String> ids = new HashSet<>();
        for (WatchSectionIconProfile profile : all) {
            assertFalse(profile.precomposed());
            assertTrue("Duplicate profileId: " + profile.profileId(), ids.add(profile.profileId()));
            assertThrows(UnsupportedOperationException.class,
                    () -> profile.variants().add(new WatchSectionIconProfile.VariantSpec(1, 32)));
        }
        assertEquals(6, ids.size());
        assertEquals(new WatchSectionIconProfile.VariantSpec(28, 66),
                WatchSectionIconProfile.ULTRA_49MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(21, 66),
                WatchSectionIconProfile.LARGE_45_46MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(19, 58),
                WatchSectionIconProfile.MEDIUM_44MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(19, 58),
                WatchSectionIconProfile.COMPACT_40_41_42MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(13, 55),
                WatchSectionIconProfile.LEGACY_42MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(11, 48),
                WatchSectionIconProfile.LEGACY_38MM.subordinateIconVariant());
    }
}
