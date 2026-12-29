package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.RemoteException;
import android.os.TransactionTooLargeException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/**
 * JVM unit tests for Android-side Apple Account auth material handoff ({@link OperationalWatchService})
 * and IPC session/accountType validation ({@link AppleAccountCompanionIpcHandler}).
 */
public final class AppleAccountBridgeAndroidTest {
    private static final UUID PAIR_1 = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PAIR_2 = UUID.fromString("22222222-3333-4444-8555-666666666666");
    private static final UUID EPOCH_1 = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID EPOCH_2 = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");

    @Test
    public void awaitAuthMaterialResultReturnsNonDestroyedMaterialOnHappyPathAndClosesOnErrors()
            throws Exception {
        Map<UUID, CompletableFuture<WatchAnisetteMaterialIpcCodec.Material>> pending = new HashMap<>();
        UUID reqOk = UUID.randomUUID();
        long highBitRinfo = 0x8000_0000_0000_0099L;

        WatchAccountsInfoCodec.WatchAkDevice sourceDev = new WatchAccountsInfoCodec.WatchAkDevice(
                "UDID-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "PROV-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "<Watch7,5> <watchOS;26.2;23S303> <com.apple.AuthKit/1>".getBytes(StandardCharsets.UTF_8),
                "AA:BB:CC:DD:EE:01".getBytes(StandardCharsets.UTF_8),
                "MLB-ANDROID-123".getBytes(StandardCharsets.UTF_8),
                "MREX3LL/A".getBytes(StandardCharsets.UTF_8),
                "1", "2", "en_US", 3L, 4L, 5L, 2L);
        WatchAnisetteCodec.AnisetteData sourceAnis = new WatchAnisetteCodec.AnisetteData(
                "MID-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                "OTP-ANDROID-LIVE".getBytes(StandardCharsets.UTF_8),
                highBitRinfo);
        WatchAnisetteMaterialIpcCodec.Material delivered;
        try {
            delivered = WatchAnisetteMaterialIpcCodec.Material.success(
                    PAIR_1, EPOCH_1, reqOk, sourceDev, sourceAnis);
        } finally {
            sourceDev.destroy();
            sourceAnis.destroy();
        }

        // Happy path: awaitAuthMaterialResult MUST hand off a live, non-destroyed Material!
        try (WatchAnisetteMaterialIpcCodec.Material result =
                     OperationalWatchService.awaitAuthMaterialResult(pending, reqOk, 5_000L, () -> {
                         CompletableFuture<WatchAnisetteMaterialIpcCodec.Material> f;
                         synchronized (pending) {
                             f = pending.get(reqOk);
                         }
                         assertNotNull(f);
                         assertTrue(f.complete(delivered));
                         return true;
                     })) {
            assertFalse("Returned Material must NOT be destroyed in finally", result.isDestroyed());
            assertTrue(result.ok());
            try (WatchAccountsInfoCodec.WatchAkDevice dev = result.copyWatchDevice();
                 WatchAnisetteCodec.AnisetteData anis = result.copyAnisette()) {
                assertNotNull("copyWatchDevice() must succeed on returned Material", dev);
                assertNotNull("copyAnisette() must succeed on returned Material", anis);
                assertFalse(dev.isDestroyed());
                assertFalse(anis.isDestroyed());
                assertEquals("UDID-ANDROID-LIVE",
                        new String(dev.uniqueDeviceIdentifierUtf8(), StandardCharsets.UTF_8));
                assertEquals("MLB-ANDROID-123",
                        new String(dev.mlbSerialNumberUtf8(), StandardCharsets.UTF_8));
                assertEquals("AA:BB:CC:DD:EE:01",
                        new String(dev.romAddressUtf8(), StandardCharsets.UTF_8));
                assertEquals("MID-ANDROID-LIVE",
                        new String(anis.machineIdUtf8(), StandardCharsets.UTF_8));
                assertEquals("OTP-ANDROID-LIVE",
                        new String(anis.oneTimePasswordUtf8(), StandardCharsets.UTF_8));
                assertEquals(highBitRinfo, anis.routingInfo());
            }
        }
        assertTrue("Pending map must be empty after happy path", pending.isEmpty());

        // Error material (!ok): throws errorCode AND destroys the received Material.
        UUID reqErr = UUID.randomUUID();
        WatchAnisetteMaterialIpcCodec.Material failMaterial =
                WatchAnisetteMaterialIpcCodec.Material.failure(PAIR_1, EPOCH_1, reqErr, "ANISETTE_MALFORMED");
        IOException errEx = assertThrows(IOException.class, () ->
                OperationalWatchService.awaitAuthMaterialResult(pending, reqErr, 5_000L, () -> {
                    synchronized (pending) {
                        pending.get(reqErr).complete(failMaterial);
                    }
                    return true;
                }));
        assertEquals("ANISETTE_MALFORMED", errEx.getMessage());
        assertTrue("Failed Material must be destroyed on error path", failMaterial.isDestroyed());
        assertTrue(pending.isEmpty());

        // Send failure: removes pending entry and cancels future so late completion cannot leak.
        UUID reqSendFail = UUID.randomUUID();
        IOException sendEx = assertThrows(IOException.class, () ->
                OperationalWatchService.awaitAuthMaterialResult(pending, reqSendFail, 5_000L, () -> false));
        assertEquals("WATCH_NOT_CONNECTED", sendEx.getMessage());
        assertTrue(pending.isEmpty());
    }

    @Test
    public void validateOptionalWatchSessionEnforcesPairAndEpochAndRejectsStaleSessions() {
        // Disconnected Watch returns WATCH_NOT_CONNECTED regardless of optional pair/epoch.
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        null, null, false, PAIR_1.toString(), EPOCH_1));
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_1.toString(), true, null, EPOCH_1));
        assertEquals("WATCH_NOT_CONNECTED",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), null));

        // Connected Watch: omitted or matching pairId/epoch passes (returns null).
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                null, null, true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                PAIR_1.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                PAIR_1.toString(), null, true, PAIR_1.toString(), EPOCH_1));
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                null, EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));

        // Stale or malformed pairId/epoch returns SESSION_MISMATCH.
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_2.toString(), EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), EPOCH_2.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        "not-a-uuid", EPOCH_1.toString(), true, PAIR_1.toString(), EPOCH_1));
        assertEquals("SESSION_MISMATCH",
                AppleAccountCompanionIpcHandler.validateOptionalWatchSessionStrings(
                        PAIR_1.toString(), "", true, PAIR_1.toString(), EPOCH_1));

        // Bundle-level validation handles matching, stale, and non-String values fail-closed.
        Bundle matching = mock(Bundle.class);
        when(matching.containsKey("pairId")).thenReturn(true);
        when(matching.get("pairId")).thenReturn(PAIR_1.toString());
        when(matching.containsKey("epoch")).thenReturn(true);
        when(matching.get("epoch")).thenReturn(EPOCH_1.toString());
        assertNull(AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                matching, true, PAIR_1.toString(), EPOCH_1));

        Bundle staleEpoch = mock(Bundle.class);
        when(staleEpoch.containsKey("pairId")).thenReturn(true);
        when(staleEpoch.get("pairId")).thenReturn(PAIR_1.toString());
        when(staleEpoch.containsKey("epoch")).thenReturn(true);
        when(staleEpoch.get("epoch")).thenReturn(EPOCH_2.toString());
        assertEquals("SESSION_MISMATCH", AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                staleEpoch, true, PAIR_1.toString(), EPOCH_1));

        Bundle nonStringPair = mock(Bundle.class);
        when(nonStringPair.containsKey("pairId")).thenReturn(true);
        when(nonStringPair.get("pairId")).thenReturn(Integer.valueOf(42));
        assertEquals("SESSION_MISMATCH", AppleAccountCompanionIpcHandler.validateOptionalWatchSession(
                nonStringPair, true, PAIR_1.toString(), EPOCH_1));
    }

    @Test
    public void authMaterialErrorCodeForStageMapsTerminalStagesToCanonicalCodes() {
        assertEquals("ANISETTE_TIMEOUT",
                OperationalWatchService.authMaterialErrorCodeForStage(BridgeCommandCodec.Stage.EXPIRED));
        assertEquals("ANISETTE_BUSY",
                OperationalWatchService.authMaterialErrorCodeForStage(BridgeCommandCodec.Stage.REJECTED));
        assertEquals("ANISETTE_FAILED",
                OperationalWatchService.authMaterialErrorCodeForStage(BridgeCommandCodec.Stage.FAILED));
        assertEquals("ANISETTE_FAILED",
                OperationalWatchService.authMaterialErrorCodeForStage(BridgeCommandCodec.Stage.UNKNOWN));
        assertEquals("ANISETTE_FAILED",
                OperationalWatchService.authMaterialErrorCodeForStage(null));
    }

    @Test
    public void supportedWatchSyncAccountTypeRestrictedToITunesStoreAndAppleAccount() {
        assertTrue(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE));
        assertTrue(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                "com.apple.account.GameCenter"));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(
                "com.apple.account.iCloud"));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(""));
        assertFalse(AppleAccountCompanionIpcHandler.isSupportedWatchSyncAccountType(null));
    }

    @Test
    public void sendWithPolicyDistinguishesDeliveredDeadClientAndTransientFailure() {
        AtomicInteger deadCallbacks = new AtomicInteger();

        assertEquals(
                CompanionBridgeService.SendOutcome.DELIVERED,
                CompanionBridgeService.sendWithPolicy(() -> { }, deadCallbacks::incrementAndGet, 102));
        assertEquals(0, deadCallbacks.get());

        assertEquals(
                CompanionBridgeService.SendOutcome.DEAD_CLIENT,
                CompanionBridgeService.sendWithPolicy(
                        () -> { throw new DeadObjectException(); },
                        deadCallbacks::incrementAndGet,
                        102));
        assertEquals(1, deadCallbacks.get());

        assertEquals(
                CompanionBridgeService.SendOutcome.DEAD_CLIENT,
                CompanionBridgeService.sendWithPolicy(
                        () -> { throw new DeadObjectException(); },
                        null,
                        102));

        assertEquals(
                CompanionBridgeService.SendOutcome.TRANSIENT_FAILURE,
                CompanionBridgeService.sendWithPolicy(
                        () -> { throw new TransactionTooLargeException("binder full"); },
                        deadCallbacks::incrementAndGet,
                        102));
        assertEquals("Transient IPC failure must NOT remove live client", 1, deadCallbacks.get());

        assertEquals(
                CompanionBridgeService.SendOutcome.TRANSIENT_FAILURE,
                CompanionBridgeService.sendWithPolicy(
                        () -> { throw new RemoteException("transient"); },
                        deadCallbacks::incrementAndGet,
                        102));
        assertEquals(1, deadCallbacks.get());
    }

    @Test
    public void statePublishCoalescerDeliversIsolatedImmediatelyAndCoalescesBurstsWithCooldown() {
        FakeScheduler scheduler = new FakeScheduler(1_000L);
        AtomicInteger deliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer coalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        scheduler,
                        () -> {
                            deliveries.incrementAndGet();
                            return false;
                        },
                        scheduler::nowMs);

        // Isolated event fires immediately via post (not postDelayed) at 0 ms.
        coalescer.requestPublish();
        assertEquals(1, scheduler.postCount);
        assertEquals(0, scheduler.postDelayedCount);
        assertEquals(1, scheduler.pendingCount());
        scheduler.runDue();
        assertEquals(1, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        // Move well past 50 ms cooldown and fire a burst of 10 simultaneous events -> 1 immediate send.
        scheduler.advanceBy(100L);
        for (int i = 0; i < 10; i++) {
            coalescer.requestPublish();
        }
        assertEquals(2, scheduler.postCount);
        assertEquals(0, scheduler.postDelayedCount);
        assertEquals(1, scheduler.pendingCount());
        scheduler.runDue();
        assertEquals(2, deliveries.get());

        // Follow-up burst 10 ms later coalesces into 1 delayed delivery at remaining 40 ms cooldown.
        scheduler.advanceBy(10L);
        for (int i = 0; i < 10; i++) {
            coalescer.requestPublish();
        }
        assertEquals(2, scheduler.postCount);
        assertEquals(1, scheduler.postDelayedCount);
        assertEquals(40L, scheduler.lastDelayMs);
        assertEquals(1, scheduler.pendingCount());

        scheduler.advanceBy(39L);
        assertEquals(2, deliveries.get());
        scheduler.advanceBy(1L);
        assertEquals(3, deliveries.get());
        assertEquals(0, scheduler.pendingCount());
    }

    @Test
    public void statePublishCoalescerEnforcesRetryBackoffCapAndResetsBudgetAfterIdle() {
        FakeScheduler scheduler = new FakeScheduler(0L);
        AtomicInteger deliveries = new AtomicInteger();
        AtomicBoolean failTransiently = new AtomicBoolean(true);
        AtomicBoolean triggerConcurrentPublish = new AtomicBoolean(true);
        CompanionBridgeService.StatePublishCoalescer[] holder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        CompanionBridgeService.StatePublishCoalescer coalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        scheduler,
                        () -> {
                            int count = deliveries.incrementAndGet();
                            if (triggerConcurrentPublish.get() && (count == 1 || count == 4)) {
                                // Concurrent state change during inFlight delivery must NOT defeat 250 ms backoff
                                // or spin past the exhausted retry budget.
                                holder[0].requestPublish();
                            }
                            return failTransiently.get();
                        },
                        scheduler::nowMs);
        holder[0] = coalescer;

        // Initial delivery fails transiently; concurrent requestPublish during inFlight is replaced by 250 ms retry.
        coalescer.requestPublish();
        scheduler.runDue();
        assertEquals(1, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.nextDueTimeMs());
        assertEquals(250L, scheduler.lastDelayMs);

        // New events during backoff window cannot defeat the 250 ms retry timer.
        scheduler.advanceBy(100L);
        for (int i = 0; i < 5; i++) {
            coalescer.requestPublish();
        }
        assertEquals(1, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.nextDueTimeMs());

        // Retry #1 at t=250, #2 at t=500, #3 at t=750 -> stops cleanly with 0 pending tasks.
        scheduler.advanceBy(149L);
        assertEquals(1, deliveries.get());
        scheduler.advanceBy(1L); // t=250 (retry 1)
        assertEquals(2, deliveries.get());
        assertEquals(500L, scheduler.nextDueTimeMs());
        scheduler.advanceBy(250L); // t=500 (retry 2)
        assertEquals(3, deliveries.get());
        assertEquals(750L, scheduler.nextDueTimeMs());
        scheduler.advanceBy(250L); // t=750 (retry 3 -> exhausted, concurrent publish also cancelled)
        assertEquals(4, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        // Long idle: no infinite retry loop.
        scheduler.advanceBy(5_000L);
        assertEquals(4, deliveries.get());

        // Fresh event after idle resets retryCount and gets a full 3-retry budget.
        triggerConcurrentPublish.set(false);
        coalescer.requestPublish();
        scheduler.runDue(); // initial attempt of new burst
        assertEquals(5, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        scheduler.advanceBy(250L); // retry 1
        assertEquals(6, deliveries.get());
        scheduler.advanceBy(250L); // retry 2
        assertEquals(7, deliveries.get());
        failTransiently.set(false);
        scheduler.advanceBy(250L); // retry 3 succeeds -> resets retryCount cleanly
        assertEquals(8, deliveries.get());
        assertEquals(0, scheduler.pendingCount());
    }

    @Test
    public void statePublishCoalescerExternalTransientFailureAndDestroy() {
        FakeScheduler scheduler = new FakeScheduler(500L);
        AtomicInteger deliveries = new AtomicInteger();
        AtomicBoolean failTransiently = new AtomicBoolean(false);
        CompanionBridgeService.StatePublishCoalescer coalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        scheduler,
                        () -> {
                            deliveries.incrementAndGet();
                            return failTransiently.get();
                        },
                        scheduler::nowMs);

        // SUBSCRIBE initial STATE transient failure schedules 250 ms delayed retry.
        coalescer.onExternalTransientFailure();
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.lastDelayMs);
        assertEquals(750L, scheduler.nextDueTimeMs());

        // Duplicate external transient failure or publish during retry window does not duplicate.
        coalescer.onExternalTransientFailure();
        coalescer.requestPublish();
        assertEquals(1, scheduler.pendingCount());

        scheduler.advanceBy(250L);
        assertEquals(1, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        // destroy() cancels pending tasks and ignores subsequent calls.
        coalescer.onExternalTransientFailure();
        assertEquals(1, scheduler.pendingCount());
        coalescer.destroy();
        assertEquals(0, scheduler.pendingCount());

        coalescer.requestPublish();
        coalescer.onExternalTransientFailure();
        assertEquals(0, scheduler.pendingCount());
        scheduler.advanceBy(1_000L);
        assertEquals(1, deliveries.get());

        // destroy() called during an inFlight failing delivery suppresses retry scheduling.
        FakeScheduler destroyDuringFlightScheduler = new FakeScheduler(0L);
        AtomicInteger flightDeliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] holder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        holder[0] = new CompanionBridgeService.StatePublishCoalescer(
                destroyDuringFlightScheduler,
                () -> {
                    flightDeliveries.incrementAndGet();
                    holder[0].destroy();
                    return true;
                },
                destroyDuringFlightScheduler::nowMs);
        holder[0].requestPublish();
        destroyDuringFlightScheduler.runDue();
        assertEquals(1, flightDeliveries.get());
        assertEquals(0, destroyDuringFlightScheduler.pendingCount());
    }

    @Test
    public void statePublishCoalescerExternalTransientFailureAfterExhaustedWaveGetsFreshRetryBudget() {
        FakeScheduler scheduler = new FakeScheduler(0L);
        AtomicInteger deliveries = new AtomicInteger();
        AtomicBoolean failTransiently = new AtomicBoolean(true);
        CompanionBridgeService.StatePublishCoalescer coalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        scheduler,
                        () -> {
                            deliveries.incrementAndGet();
                            return failTransiently.get();
                        },
                        scheduler::nowMs);

        // Exhaust all 3 retries in an initial wave and return to idle.
        coalescer.requestPublish();
        scheduler.runDue();
        assertEquals(1, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.nextDueTimeMs());
        scheduler.advanceBy(250L); // retry 1
        assertEquals(2, deliveries.get());
        scheduler.advanceBy(250L); // retry 2
        assertEquals(3, deliveries.get());
        scheduler.advanceBy(250L); // retry 3 -> exhausted, returns to clean idle
        assertEquals(4, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        // External transient failure after idle starts a fresh 250 ms retry wave.
        coalescer.onExternalTransientFailure();
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.lastDelayMs);
        assertEquals(1_000L, scheduler.nextDueTimeMs());

        // Fresh wave still caps cleanly at 3 retries if failures persist.
        scheduler.advanceBy(249L);
        assertEquals(4, deliveries.get());
        scheduler.advanceBy(1L); // t=1000 (external wave retry 1)
        assertEquals(5, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.lastDelayMs);
        assertEquals(1_250L, scheduler.nextDueTimeMs());

        scheduler.advanceBy(250L); // t=1250 (external wave retry 2)
        assertEquals(6, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.lastDelayMs);
        assertEquals(1_500L, scheduler.nextDueTimeMs());

        scheduler.advanceBy(250L); // t=1500 (external wave retry 3 -> exhausted)
        assertEquals(7, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        scheduler.advanceBy(5_000L);
        assertEquals(7, deliveries.get());

        // Another external transient failure after the exhausted external wave can recover cleanly.
        failTransiently.set(false);
        coalescer.onExternalTransientFailure();
        assertEquals(1, scheduler.pendingCount());
        assertEquals(250L, scheduler.lastDelayMs);
        assertEquals(6_750L, scheduler.nextDueTimeMs());
        scheduler.advanceBy(250L);
        assertEquals(8, deliveries.get());
        assertEquals(0, scheduler.pendingCount());
    }

    @Test
    public void statePublishCoalescerExternalTransientFailureDuringInFlightAvoidsDoubleScheduleAndPreservesBudget() {
        // Case 1: onExternalTransientFailure() while inFlight == true and deliverer returns true.
        FakeScheduler failingScheduler = new FakeScheduler(100L);
        AtomicInteger failingDeliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] failingHolder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        failingHolder[0] = new CompanionBridgeService.StatePublishCoalescer(
                failingScheduler,
                () -> {
                    int attempt = failingDeliveries.incrementAndGet();
                    if (attempt == 1) {
                        failingHolder[0].onExternalTransientFailure();
                        assertEquals(
                                "Scheduler must not be called while inFlight == true",
                                0,
                                failingScheduler.pendingCount());
                    }
                    return true;
                },
                failingScheduler::nowMs);

        failingHolder[0].requestPublish();
        failingScheduler.runDue();
        assertEquals(1, failingDeliveries.get());
        assertEquals(1, failingScheduler.postCount);
        assertEquals(1, failingScheduler.postDelayedCount);
        assertEquals(1, failingScheduler.pendingCount());
        assertEquals(250L, failingScheduler.lastDelayMs);
        assertEquals(350L, failingScheduler.nextDueTimeMs());

        // Full 3 retries occur cleanly at 250 ms intervals (retryCount not double-incremented).
        failingScheduler.advanceBy(249L);
        assertEquals(1, failingDeliveries.get());
        failingScheduler.advanceBy(1L); // t=350 (retry 1)
        assertEquals(2, failingDeliveries.get());
        assertEquals(1, failingScheduler.pendingCount());
        assertEquals(250L, failingScheduler.lastDelayMs);
        assertEquals(600L, failingScheduler.nextDueTimeMs());

        failingScheduler.advanceBy(250L); // t=600 (retry 2)
        assertEquals(3, failingDeliveries.get());
        assertEquals(1, failingScheduler.pendingCount());
        assertEquals(250L, failingScheduler.lastDelayMs);
        assertEquals(850L, failingScheduler.nextDueTimeMs());

        failingScheduler.advanceBy(250L); // t=850 (retry 3 -> exhausted)
        assertEquals(4, failingDeliveries.get());
        assertEquals(0, failingScheduler.pendingCount());
        assertEquals(1, failingScheduler.postCount);
        assertEquals(3, failingScheduler.postDelayedCount);

        // Case 2: onExternalTransientFailure() while inFlight == true and deliverer returns false.
        FakeScheduler succeedingScheduler = new FakeScheduler(200L);
        AtomicInteger succeedingDeliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] succeedingHolder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        succeedingHolder[0] = new CompanionBridgeService.StatePublishCoalescer(
                succeedingScheduler,
                () -> {
                    int attempt = succeedingDeliveries.incrementAndGet();
                    if (attempt == 1) {
                        succeedingHolder[0].onExternalTransientFailure();
                        succeedingHolder[0].onExternalTransientFailure();
                        assertEquals(
                                "Scheduler must not be called while inFlight == true",
                                0,
                                succeedingScheduler.pendingCount());
                        return false;
                    }
                    return true;
                },
                succeedingScheduler::nowMs);

        succeedingHolder[0].requestPublish();
        succeedingScheduler.runDue();
        assertEquals(1, succeedingDeliveries.get());
        assertEquals(1, succeedingScheduler.postCount);
        assertEquals(1, succeedingScheduler.postDelayedCount);
        assertEquals(1, succeedingScheduler.pendingCount());
        assertEquals(250L, succeedingScheduler.lastDelayMs);
        assertEquals(450L, succeedingScheduler.nextDueTimeMs());

        // Full 3 retries occur cleanly at 250 ms intervals, never a 0 ms duplicate fire.
        succeedingScheduler.advanceBy(249L);
        assertEquals(1, succeedingDeliveries.get());
        succeedingScheduler.advanceBy(1L); // t=450 (retry 1)
        assertEquals(2, succeedingDeliveries.get());
        assertEquals(1, succeedingScheduler.pendingCount());
        assertEquals(250L, succeedingScheduler.lastDelayMs);
        assertEquals(700L, succeedingScheduler.nextDueTimeMs());

        succeedingScheduler.advanceBy(250L); // t=700 (retry 2)
        assertEquals(3, succeedingDeliveries.get());
        assertEquals(1, succeedingScheduler.pendingCount());
        assertEquals(250L, succeedingScheduler.lastDelayMs);
        assertEquals(950L, succeedingScheduler.nextDueTimeMs());

        succeedingScheduler.advanceBy(250L); // t=950 (retry 3 -> exhausted)
        assertEquals(4, succeedingDeliveries.get());
        assertEquals(0, succeedingScheduler.pendingCount());
        assertEquals(1, succeedingScheduler.postCount);
        assertEquals(3, succeedingScheduler.postDelayedCount);
    }

    @Test
    public void statePublishCoalescerConcurrentPublishDuringSuccessfulInFlightRespectsBurstCooldown() {
        FakeScheduler scheduler = new FakeScheduler(1_000L);
        AtomicInteger deliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] holder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        holder[0] = new CompanionBridgeService.StatePublishCoalescer(
                scheduler,
                () -> {
                    int attempt = deliveries.incrementAndGet();
                    if (attempt == 1) {
                        holder[0].requestPublish();
                        holder[0].requestPublish();
                        assertEquals(
                                "Scheduler must not be called while inFlight == true",
                                0,
                                scheduler.pendingCount());
                    }
                    return false;
                },
                scheduler::nowMs);

        holder[0].requestPublish();
        assertEquals(1, scheduler.postCount);
        assertEquals(0, scheduler.postDelayedCount);
        scheduler.runDue();

        // Follow-up is preserved and scheduled with 50 ms burst cooldown (NOT 0 ms immediate post).
        assertEquals(1, deliveries.get());
        assertEquals(1, scheduler.postCount);
        assertEquals(1, scheduler.postDelayedCount);
        assertEquals(1, scheduler.pendingCount());
        assertEquals(50L, scheduler.lastDelayMs);
        assertEquals(1_050L, scheduler.nextDueTimeMs());

        scheduler.advanceBy(49L);
        assertEquals(1, deliveries.get());
        assertEquals(1, scheduler.pendingCount());
        scheduler.advanceBy(1L);
        assertEquals(2, deliveries.get());
        assertEquals(0, scheduler.pendingCount());

        // When burstCooldownMs == 0, concurrent follow-up posts immediately after inFlight completes.
        FakeScheduler zeroCooldownScheduler = new FakeScheduler(0L);
        AtomicInteger zeroCooldownDeliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] zeroCooldownHolder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        zeroCooldownHolder[0] = new CompanionBridgeService.StatePublishCoalescer(
                zeroCooldownScheduler,
                () -> {
                    if (zeroCooldownDeliveries.incrementAndGet() == 1) {
                        zeroCooldownHolder[0].requestPublish();
                        assertEquals(0, zeroCooldownScheduler.pendingCount());
                    }
                    return false;
                },
                zeroCooldownScheduler::nowMs,
                0L,
                250L,
                3);

        zeroCooldownHolder[0].requestPublish();
        zeroCooldownScheduler.runDue();
        assertEquals(2, zeroCooldownDeliveries.get());
        assertEquals(2, zeroCooldownScheduler.postCount);
        assertEquals(0, zeroCooldownScheduler.postDelayedCount);
        assertEquals(0, zeroCooldownScheduler.pendingCount());
    }

    @Test
    public void statePublishCoalescerResetsInFlightAndRetryBudgetWhenDelivererThrows() {
        // Case 1: RuntimeException on initial delivery resets inFlight and retryCount cleanly.
        FakeScheduler initialThrowScheduler = new FakeScheduler(0L);
        AtomicInteger initialThrowDeliveries = new AtomicInteger();
        AtomicBoolean throwOnInitial = new AtomicBoolean(true);
        AtomicBoolean failTransientlyInitial = new AtomicBoolean(true);
        CompanionBridgeService.StatePublishCoalescer initialThrowCoalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        initialThrowScheduler,
                        () -> {
                            initialThrowDeliveries.incrementAndGet();
                            if (throwOnInitial.get()) {
                                throw new IllegalStateException("initial delivery failure");
                            }
                            return failTransientlyInitial.get();
                        },
                        initialThrowScheduler::nowMs);

        initialThrowCoalescer.requestPublish();
        IllegalStateException initialEx = assertThrows(
                IllegalStateException.class,
                initialThrowScheduler::runDue);
        assertEquals("initial delivery failure", initialEx.getMessage());
        assertEquals(1, initialThrowDeliveries.get());
        assertEquals(0, initialThrowScheduler.pendingCount());

        // Subsequent requestPublish() works normally (respects cooldown, gets full 3-retry budget).
        throwOnInitial.set(false);
        initialThrowCoalescer.requestPublish();
        assertEquals(1, initialThrowScheduler.pendingCount());
        assertEquals(50L, initialThrowScheduler.lastDelayMs);
        initialThrowScheduler.advanceBy(50L); // t=50 (initial attempt of fresh wave)
        assertEquals(2, initialThrowDeliveries.get());
        assertEquals(1, initialThrowScheduler.pendingCount());
        assertEquals(250L, initialThrowScheduler.lastDelayMs);
        assertEquals(300L, initialThrowScheduler.nextDueTimeMs());

        initialThrowScheduler.advanceBy(250L); // t=300 (retry 1)
        assertEquals(3, initialThrowDeliveries.get());
        initialThrowScheduler.advanceBy(250L); // t=550 (retry 2)
        assertEquals(4, initialThrowDeliveries.get());
        initialThrowScheduler.advanceBy(250L); // t=800 (retry 3 -> exhausted)
        assertEquals(5, initialThrowDeliveries.get());
        assertEquals(0, initialThrowScheduler.pendingCount());

        // Case 2: RuntimeException mid-retry-wave resets inFlight and retryCount cleanly.
        FakeScheduler midWaveScheduler = new FakeScheduler(0L);
        AtomicInteger midWaveDeliveries = new AtomicInteger();
        AtomicInteger throwOnAttempt = new AtomicInteger(3);
        AtomicBoolean failTransientlyMidWave = new AtomicBoolean(true);
        CompanionBridgeService.StatePublishCoalescer midWaveCoalescer =
                new CompanionBridgeService.StatePublishCoalescer(
                        midWaveScheduler,
                        () -> {
                            int attempt = midWaveDeliveries.incrementAndGet();
                            if (attempt == throwOnAttempt.get()) {
                                throw new IllegalStateException("mid-wave delivery failure");
                            }
                            return failTransientlyMidWave.get();
                        },
                        midWaveScheduler::nowMs);

        midWaveCoalescer.requestPublish();
        midWaveScheduler.runDue(); // t=0, attempt 1 fails -> retryCount=1
        assertEquals(1, midWaveDeliveries.get());
        midWaveScheduler.advanceBy(250L); // t=250, attempt 2 (retry 1) fails -> retryCount=2
        assertEquals(2, midWaveDeliveries.get());
        assertEquals(500L, midWaveScheduler.nextDueTimeMs());

        IllegalStateException midWaveEx = assertThrows(
                IllegalStateException.class,
                () -> midWaveScheduler.advanceBy(250L)); // t=500, attempt 3 (retry 2) throws
        assertEquals("mid-wave delivery failure", midWaveEx.getMessage());
        assertEquals(3, midWaveDeliveries.get());
        assertEquals(0, midWaveScheduler.pendingCount());

        // Subsequent onExternalTransientFailure() gets a full 3-retry budget (retryCount was reset to 0).
        midWaveCoalescer.onExternalTransientFailure();
        assertEquals(1, midWaveScheduler.pendingCount());
        assertEquals(250L, midWaveScheduler.lastDelayMs);
        assertEquals(750L, midWaveScheduler.nextDueTimeMs());

        midWaveScheduler.advanceBy(250L); // t=750 (external wave retry 1)
        assertEquals(4, midWaveDeliveries.get());
        assertEquals(1, midWaveScheduler.pendingCount());
        assertEquals(1_000L, midWaveScheduler.nextDueTimeMs());

        midWaveScheduler.advanceBy(250L); // t=1000 (external wave retry 2)
        assertEquals(5, midWaveDeliveries.get());
        assertEquals(1, midWaveScheduler.pendingCount());
        assertEquals(1_250L, midWaveScheduler.nextDueTimeMs());

        midWaveScheduler.advanceBy(250L); // t=1250 (external wave retry 3 -> exhausted)
        assertEquals(6, midWaveDeliveries.get());
        assertEquals(0, midWaveScheduler.pendingCount());

        // Another mid-wave throw followed immediately by requestPublish() also recovers cleanly.
        midWaveScheduler.advanceBy(50L); // t=1300
        throwOnAttempt.set(8);
        midWaveCoalescer.requestPublish();
        midWaveScheduler.runDue(); // attempt 7 fails -> retryCount=1
        assertEquals(7, midWaveDeliveries.get());
        assertThrows(
                IllegalStateException.class,
                () -> midWaveScheduler.advanceBy(250L)); // t=1550, attempt 8 (retry 1) throws
        assertEquals(8, midWaveDeliveries.get());
        assertEquals(0, midWaveScheduler.pendingCount());

        failTransientlyMidWave.set(false);
        midWaveCoalescer.requestPublish();
        assertEquals(1, midWaveScheduler.pendingCount());
        assertEquals(50L, midWaveScheduler.lastDelayMs);
        midWaveScheduler.advanceBy(50L); // t=1600
        assertEquals(9, midWaveDeliveries.get());
        assertEquals(0, midWaveScheduler.pendingCount());

        // Case 3: onExternalTransientFailure() while in-flight and deliverer throws does not
        // schedule a retry during unwind and leaves a full 3-retry budget for subsequent failures.
        FakeScheduler extFailThrowScheduler = new FakeScheduler(0L);
        AtomicInteger extFailThrowDeliveries = new AtomicInteger();
        AtomicBoolean throwWithExtFail = new AtomicBoolean(true);
        CompanionBridgeService.StatePublishCoalescer[] extFailHolder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        extFailHolder[0] = new CompanionBridgeService.StatePublishCoalescer(
                extFailThrowScheduler,
                () -> {
                    extFailThrowDeliveries.incrementAndGet();
                    if (throwWithExtFail.get()) {
                        extFailHolder[0].onExternalTransientFailure();
                        assertEquals(0, extFailThrowScheduler.pendingCount());
                        throw new IllegalStateException("in-flight throw with external failure");
                    }
                    return true;
                },
                extFailThrowScheduler::nowMs);

        extFailHolder[0].requestPublish();
        IllegalStateException extFailThrowEx = assertThrows(
                IllegalStateException.class,
                extFailThrowScheduler::runDue);
        assertEquals("in-flight throw with external failure", extFailThrowEx.getMessage());
        assertEquals(1, extFailThrowDeliveries.get());
        assertEquals(0, extFailThrowScheduler.pendingCount());
        assertEquals(1, extFailThrowScheduler.postCount);
        assertEquals(0, extFailThrowScheduler.postDelayedCount);

        // Subsequent onExternalTransientFailure() gets a full 3-retry budget at 250 ms intervals.
        throwWithExtFail.set(false);
        extFailHolder[0].onExternalTransientFailure();
        assertEquals(1, extFailThrowScheduler.pendingCount());
        assertEquals(250L, extFailThrowScheduler.lastDelayMs);
        assertEquals(250L, extFailThrowScheduler.nextDueTimeMs());

        extFailThrowScheduler.advanceBy(250L); // t=250 (retry 1)
        assertEquals(2, extFailThrowDeliveries.get());
        assertEquals(1, extFailThrowScheduler.pendingCount());
        assertEquals(250L, extFailThrowScheduler.lastDelayMs);
        assertEquals(500L, extFailThrowScheduler.nextDueTimeMs());

        extFailThrowScheduler.advanceBy(250L); // t=500 (retry 2)
        assertEquals(3, extFailThrowDeliveries.get());
        assertEquals(1, extFailThrowScheduler.pendingCount());
        assertEquals(250L, extFailThrowScheduler.lastDelayMs);
        assertEquals(750L, extFailThrowScheduler.nextDueTimeMs());

        extFailThrowScheduler.advanceBy(250L); // t=750 (retry 3 -> exhausted)
        assertEquals(4, extFailThrowDeliveries.get());
        assertEquals(0, extFailThrowScheduler.pendingCount());
        assertEquals(1, extFailThrowScheduler.postCount);
        assertEquals(3, extFailThrowScheduler.postDelayedCount);

        // Case 4: destroy() while in-flight and deliverer throws still propagates the exception
        // cleanly, schedules nothing, and ignores subsequent publish/failure signals.
        FakeScheduler destroyThrowScheduler = new FakeScheduler(0L);
        AtomicInteger destroyThrowDeliveries = new AtomicInteger();
        CompanionBridgeService.StatePublishCoalescer[] destroyHolder =
                new CompanionBridgeService.StatePublishCoalescer[1];
        destroyHolder[0] = new CompanionBridgeService.StatePublishCoalescer(
                destroyThrowScheduler,
                () -> {
                    destroyThrowDeliveries.incrementAndGet();
                    destroyHolder[0].destroy();
                    throw new IllegalStateException("in-flight throw after destroy");
                },
                destroyThrowScheduler::nowMs);

        destroyHolder[0].requestPublish();
        IllegalStateException destroyThrowEx = assertThrows(
                IllegalStateException.class,
                destroyThrowScheduler::runDue);
        assertEquals("in-flight throw after destroy", destroyThrowEx.getMessage());
        assertEquals(1, destroyThrowDeliveries.get());
        assertEquals(0, destroyThrowScheduler.pendingCount());
        assertEquals(1, destroyThrowScheduler.postCount);
        assertEquals(0, destroyThrowScheduler.postDelayedCount);

        destroyHolder[0].requestPublish();
        destroyHolder[0].onExternalTransientFailure();
        assertEquals(0, destroyThrowScheduler.pendingCount());
        assertEquals(1, destroyThrowScheduler.postCount);
        assertEquals(0, destroyThrowScheduler.postDelayedCount);
    }

    @Test
    public void formatWatchAccountSyncLogIncludesDiagnosticFieldsAndWithholdsValues() {
        WatchAccountSyncCodec.SyncSnapshot failed = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION,
                PAIR_1,
                EPOCH_1,
                7L,
                1_700_000_000_000L,
                WatchAccountSyncCodec.SyncState.FAILED,
                "PUSH_ITUNES_STORE",
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                WatchAccountSyncCodec.CMD_NEW,
                Boolean.FALSE,
                "com.apple.accounts",
                Long.valueOf(5L),
                "WATCH_REJECTED",
                null,
                null,
                0L,
                false);
        assertEquals(
                "rev=7 state=FAILED op=PUSH_ITUNES_STORE error=WATCH_REJECTED"
                        + " domain=com.apple.accounts code=5; values logged=false.",
                OperationalWatchService.formatWatchAccountSyncLog(failed));

        WatchAccountSyncCodec.SyncSnapshot minimal = new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION,
                PAIR_1,
                EPOCH_1,
                1L,
                1_700_000_000_100L,
                WatchAccountSyncCodec.SyncState.SYNCED,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0L,
                false);
        assertEquals(
                "rev=1 state=SYNCED; values logged=false.",
                OperationalWatchService.formatWatchAccountSyncLog(minimal));
    }

    private static final class FakeScheduler
            implements CompanionBridgeService.StatePublishCoalescer.Scheduler {
        private static final class ScheduledTask {
            final Runnable runnable;
            final long dueMs;

            ScheduledTask(Runnable runnable, long dueMs) {
                this.runnable = runnable;
                this.dueMs = dueMs;
            }
        }

        private long nowMs;
        private final List<ScheduledTask> tasks = new ArrayList<>();
        int postCount;
        int postDelayedCount;
        long lastDelayMs = -1L;

        FakeScheduler(long initialNowMs) {
            this.nowMs = initialNowMs;
        }

        long nowMs() {
            return nowMs;
        }

        int pendingCount() {
            return tasks.size();
        }

        long nextDueTimeMs() {
            long min = Long.MAX_VALUE;
            for (ScheduledTask task : tasks) {
                if (task.dueMs < min) {
                    min = task.dueMs;
                }
            }
            return min;
        }

        @Override
        public void post(Runnable r) {
            postCount++;
            tasks.add(new ScheduledTask(r, nowMs));
        }

        @Override
        public void postDelayed(Runnable r, long delayMs) {
            postDelayedCount++;
            lastDelayMs = delayMs;
            tasks.add(new ScheduledTask(r, nowMs + delayMs));
        }

        @Override
        public void removeCallbacks(Runnable r) {
            tasks.removeIf(task -> task.runnable == r);
        }

        void advanceBy(long deltaMs) {
            nowMs += deltaMs;
            runDue();
        }

        void runDue() {
            while (true) {
                int bestIndex = -1;
                long bestDue = Long.MAX_VALUE;
                for (int i = 0; i < tasks.size(); i++) {
                    ScheduledTask task = tasks.get(i);
                    if (task.dueMs <= nowMs && task.dueMs < bestDue) {
                        bestDue = task.dueMs;
                        bestIndex = i;
                    }
                }
                if (bestIndex < 0) {
                    return;
                }
                ScheduledTask next = tasks.remove(bestIndex);
                next.runnable.run();
            }
        }
    }
}
