package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.CompanionConnectionPolicy.Decision.*;
import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.ErtmKeepalive;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.Keepalive;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.LeParameters;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.LeScheduler;
import dev.applewatchandroid.bridge.WatchLinkPowerPolicy.Mode;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class OperationalPolicyAndTrackerTest {
    private static final String PAIR = "79105820-c9ef-4b5c-b2aa-16938715ed30";
    private static final String OTHER = "ba670763-622e-4fab-a98a-a507f65e0b75";

    private final List<BridgeCommandCodec.Status> receipts = new ArrayList<>();
    private final OperationalRequestTracker tracker = new OperationalRequestTracker(2, receipts::add);

    private static CompanionConnectionPolicy.State connectionState(
            boolean pair,
            boolean activated,
            boolean eligible,
            boolean matching,
            boolean operational,
            boolean setup) {
        return new CompanionConnectionPolicy.State(true, true, pair, activated, eligible, matching, operational, setup);
    }

    private BridgeCommandCodec.Request request(UUID epoch, long deadline) {
        return new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, "REQUEST_REGISTRY");
    }

    private BridgeCommandCodec.Stage lastStage() {
        return receipts.get(receipts.size() - 1).stage();
    }

    private static byte[] updateComplete(int status, int handle, int interval, int latency, int timeout) {
        return new byte[]{
            0x3e,
            10,
            3,
            (byte) status,
            (byte) handle,
            (byte) (handle >>> 8),
            (byte) interval,
            (byte) (interval >>> 8),
            (byte) latency,
            0,
            (byte) timeout,
            (byte) (timeout >>> 8)
        };
    }

    // --- CompanionConnectionPolicy ---

    @Test
    public void emptyStoreCanPairButCannotConnectOrConfirm() {
        var empty = connectionState(false, false, false, false, false, false);
        assertEquals(START_SETUP, CompanionConnectionPolicy.decide("beginPairing", empty));
        assertEquals(REJECTED, CompanionConnectionPolicy.decide("connectWatch", empty));
        assertEquals(REJECTED, CompanionConnectionPolicy.decide("confirmSetup", empty));
    }

    @Test
    public void existingPairCannotBeReplacedEvenWhenDisconnected() {
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "beginPairing", connectionState(true, true, true, true, false, false)));
    }

    @Test
    public void opticalReplacementRequiresExactSavedPairAndExclusiveIdleOwner() {
        assertEquals(
                START_SETUP,
                CompanionConnectionPolicy.decide(
                        "beginOpticalPairing", connectionState(false, false, false, false, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "beginOpticalPairing", connectionState(true, true, true, true, false, false)));
        assertEquals(
                START_SETUP,
                CompanionConnectionPolicy.decide(
                        "replacePairOptically", connectionState(true, true, true, true, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "replacePairOptically", connectionState(true, true, true, false, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "replacePairOptically", connectionState(false, false, false, false, false, false)));
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "replacePairOptically", connectionState(true, true, true, true, true, false)));
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "replacePairOptically", connectionState(true, true, true, true, false, true)));
    }

    @Test
    public void partialPairResumesOnlyTheSameIdentity() {
        assertEquals(
                START_SETUP,
                CompanionConnectionPolicy.decide(
                        "resumeSetup", connectionState(true, true, false, true, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "resumeSetup", connectionState(true, true, false, false, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "connectWatch", connectionState(true, true, false, true, false, false)));
    }

    @Test
    public void normalModeRequiresOwnerConfirmationAndExactPair() {
        assertEquals(
                START_OPERATIONAL,
                CompanionConnectionPolicy.decide(
                        "connectWatch", connectionState(true, true, true, true, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "connectWatch", connectionState(true, true, true, false, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "resumeSetup", connectionState(true, true, true, true, false, false)));
    }

    @Test
    public void visibleFaceCanBeConfirmedDuringTheSameActivatedSetup() {
        assertEquals(
                FORWARD_SETUP,
                CompanionConnectionPolicy.decide(
                        "confirmSetup", connectionState(true, true, false, true, false, true)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "confirmSetup", connectionState(true, false, false, true, false, true)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "confirmSetup", connectionState(true, true, false, false, false, true)));
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "confirmSetup", connectionState(true, true, true, true, true, false)));
    }

    @Test
    public void setupInputNeverEntersOperationalHal() {
        for (String method : new String[]{"submitPin", "selectDiscoveredWatch", "activationResponse"}) {
            assertEquals(
                    REJECTED,
                    CompanionConnectionPolicy.decide(method, connectionState(true, true, true, true, true, false)));
            assertEquals(
                    FORWARD_SETUP,
                    CompanionConnectionPolicy.decide(method, connectionState(true, false, false, true, false, true)));
            assertEquals(
                    REJECTED,
                    CompanionConnectionPolicy.decide(method, connectionState(true, false, false, true, false, false)));
        }
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "finishSetup", connectionState(true, false, false, true, false, true)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "finishSetup", connectionState(true, true, true, true, true, false)));
    }

    @Test
    public void inFlightStartOrStopPreventsAnotherOwner() {
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "beginPairing", connectionState(false, false, false, false, false, true)));
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "connectWatch", connectionState(true, true, true, true, true, false)));
        assertEquals(
                STOP_SESSION,
                CompanionConnectionPolicy.decide(
                        "disconnectWatch", connectionState(true, true, true, true, true, false)));
    }

    @Test
    public void unreadableStoreCannotBeTreatedAsEmpty() {
        assertEquals(
                UNAVAILABLE,
                CompanionConnectionPolicy.decide(
                        "beginPairing",
                        new CompanionConnectionPolicy.State(true, false, false, false, false, false, false, false)));
    }

    @Test
    public void stopDoesNotRequirePermissionButStartDoes() {
        var denied = new CompanionConnectionPolicy.State(false, true, true, true, true, true, true, false);
        assertEquals(STOP_SESSION, CompanionConnectionPolicy.decide("disconnectWatch", denied));
        assertEquals(PERMISSION_REQUIRED, CompanionConnectionPolicy.decide("connectWatch", denied));
        assertEquals(BUSY, CompanionConnectionPolicy.decide("unpairWatch", denied));

        // Saved or unreadable pairs can be removed while idle even without Bluetooth permission.
        var idleNoPerm = new CompanionConnectionPolicy.State(false, true, true, true, true, true, false, false);
        assertEquals(FORGET_PAIR, CompanionConnectionPolicy.decide("unpairWatch", idleNoPerm));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "unpairWatch", connectionState(true, true, true, false, false, false)));
        assertEquals(
                REJECTED,
                CompanionConnectionPolicy.decide(
                        "unpairWatch", connectionState(false, false, false, false, false, false)));
        assertEquals(
                BUSY,
                CompanionConnectionPolicy.decide(
                        "unpairWatch", connectionState(true, true, true, true, false, true)));
        var corruptIdle = new CompanionConnectionPolicy.State(false, false, false, false, false, false, false, false);
        assertEquals(FORGET_PAIR, CompanionConnectionPolicy.decide("unpairWatch", corruptIdle));
    }

    // --- OperationalRequestTracker ---

    @Test
    public void consumedMediaBurstCannotExhaustLedgerOrEvictAnOutstandingCommand() {
        UUID epoch = tracker.newEpoch();
        var command = request(epoch, 60000);
        assertTrue(tracker.accept(command, 0, () -> true));
        String payload =
                NowPlayingCodec.SNAPSHOT + Base64.getEncoder().encodeToString(NowPlayingCodec.State.empty().encode());
        String result = NowPlayingCodec.RESULT
                + Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(Map.of("success", true)));
        for (int i = 0; i < 1000; i++) {
            var snapshot = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 60000, i % 2 == 0 ? payload : result);
            assertTrue(tracker.accept(snapshot, 1, () -> true));
            tracker.mediaConsumed(snapshot);
            assertEquals(BridgeCommandCodec.Stage.HAL_CONSUMED, lastStage());
        }
        assertTrue(tracker.canSend(command, 1));
        assertFalse(tracker.accept(command, 1, () -> {
            fail("Duplicated outstanding command");
            return true;
        }));
        assertThrows(IllegalArgumentException.class, () -> tracker.mediaSuperseded(command));
        assertTrue(tracker.canSend(command, 1));
    }

    @Test
    public void inventoryPayloadCorrelationOnlyCompletesMatchingLiveDiagnosticCommand() {
        UUID epoch = tracker.newEpoch();
        var inventory =
                new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, SysdiagnoseArchiveInventory.COMMAND);
        tracker.accept(inventory, 0, () -> true);
        tracker.diagnosticInventoryResponse(inventory.id(), 1);
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, lastStage());
        tracker.idsQueued(inventory, SysdiagnoseArchiveInventory.TOPIC, "inventory-ids", 7);
        tracker.diagnosticInventoryResponse(UUID.randomUUID(), 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, lastStage());
        tracker.diagnosticInventoryResponse(inventory.id(), 2);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, lastStage());
        int count = receipts.size();
        tracker.diagnosticInventoryResponse(inventory.id(), 3);
        assertEquals(count, receipts.size());
        var ordinary = request(epoch, 1000);
        tracker.accept(ordinary, 0, () -> true);
        tracker.idsQueued(ordinary, SysdiagnoseArchiveInventory.TOPIC, "wrong-command", 7);
        tracker.diagnosticInventoryResponse(ordinary.id(), 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, lastStage());
    }

    @Test
    public void expiredOrDisconnectedInventoryCannotBeCompletedByLatePayload() {
        UUID epoch = tracker.newEpoch();
        var inventory =
                new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, SysdiagnoseArchiveInventory.COMMAND);
        tracker.accept(inventory, 0, () -> true);
        tracker.idsQueued(inventory, SysdiagnoseArchiveInventory.TOPIC, "inventory-ids", 7);
        tracker.diagnosticInventoryResponse(inventory.id(), 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        tracker.newEpoch();
        tracker.diagnosticInventoryResponse(inventory.id(), 1001);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
    }

    @Test
    public void inventoryPayloadCannotBypassExpectedTopicOrType() {
        for (boolean wrongTopic : new boolean[]{true, false}) {
            UUID epoch = tracker.newEpoch();
            var inventory =
                    new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, SysdiagnoseArchiveInventory.COMMAND);
            tracker.accept(inventory, 0, () -> true);
            tracker.idsQueued(
                    inventory,
                    wrongTopic ? "other-topic" : SysdiagnoseArchiveInventory.TOPIC,
                    "inventory-ids",
                    wrongTopic ? 7 : 9);
            tracker.diagnosticInventoryResponse(inventory.id(), 2);
            assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, lastStage());
        }
    }

    @Test
    public void onlyExactApplicationAckCorrelatesAndNeverMeansApplied() {
        var request = request(tracker.newEpoch(), 60_000);
        assertTrue(tracker.accept(request, 0, () -> true));
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, lastStage());
        tracker.idsQueued(request, "registry", "actual-message", 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, lastStage());
        tracker.appAck("other-topic", "actual-message", 1);
        tracker.appAck("registry", "other-message", 1);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, lastStage());
        tracker.appAck("registry", "actual-message", 1);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, lastStage());
        tracker.appResponse("registry", "actual-message", 2, false, 2);
        tracker.appResponse("registry", "actual-message", 3, true, 2);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, lastStage());
        tracker.appResponse("registry", "actual-message", 2, true, 2);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, lastStage());
        assertFalse(Arrays.stream(BridgeCommandCodec.Stage.values()).anyMatch(s -> s.name().equals("APPLIED")));
    }

    @Test
    public void completeMarksMultiFrameRequestTerminalWithoutExtraReceipt() {
        UUID epoch = tracker.newEpoch();
        var request = request(epoch, 60_000);
        assertTrue(tracker.accept(request, 0, () -> true));
        tracker.idsQueued(request, NativeEventKitSyncCodec.TOPIC, "eventkit-message", EventKitSyncProtocol.START);
        tracker.appAck(NativeEventKitSyncCodec.TOPIC, "eventkit-message", 1);
        int count = receipts.size();
        assertTrue(tracker.complete(request.id(), epoch, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
        assertFalse(tracker.complete(request.id(), epoch, BridgeCommandCodec.Stage.FAILED));
        assertEquals(count, receipts.size());
        tracker.expire(60_001);
        assertEquals(count, receipts.size());
        assertFalse(tracker.canSend(request, 60_001));
        assertFalse(tracker.isPending(request, 60_001));
    }

    @Test
    public void completeCannotOverwriteExpiredTerminalReceipt() {
        UUID epoch = tracker.newEpoch();
        var request = request(epoch, 60_000);
        assertTrue(tracker.accept(request, 0, () -> true));
        tracker.idsQueued(request, NativeEventKitSyncCodec.TOPIC, "eventkit-message", EventKitSyncProtocol.START);
        tracker.expire(60_001);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        int count = receipts.size();
        assertFalse(tracker.complete(request.id(), epoch, BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED));
        assertEquals(count, receipts.size());
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, receipts.get(receipts.size() - 1).stage());
    }

    @Test
    public void calendarRequestGetsExtendedBoundedDeadline() {
        UUID epoch = tracker.newEpoch();
        var snapshot = new EventKitCalendarCommand.Snapshot(List.of(), List.of());
        var calendar = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                EventKitCalendarCommand.REQUEST_TIMEOUT_MS, EventKitCalendarCommand.command(snapshot));
        assertTrue(tracker.accept(calendar, 0, () -> true));
        assertTrue(tracker.isPending(calendar, EventKitCalendarCommand.REQUEST_TIMEOUT_MS - 1));
        var tooLong = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                EventKitCalendarCommand.REQUEST_TIMEOUT_MS + 1, EventKitCalendarCommand.command(snapshot));
        assertFalse(tracker.accept(tooLong, 0, () -> true));
    }

    @Test
    public void calendarOnlyCompanionCommandIsAllowedAndConsumedByTracker() {
        assertTrue(OperationalCommandPolicy.isAllowed(WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND));
        assertTrue(OperationalCommandPolicy.isAllowed(WeatherCompanionCatalog.COMMAND));
        assertTrue(OperationalCommandPolicy.isAllowed(WeatherCompanionCatalog.DISABLE));

        UUID epoch = tracker.newEpoch();
        var calendarCompanion = new BridgeCommandCodec.Request(
                UUID.randomUUID(), epoch, 60_000, WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND);
        assertTrue(tracker.accept(calendarCompanion, 0, () -> true));
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, lastStage());
        tracker.counterpartConsumed(calendarCompanion);
        assertEquals(BridgeCommandCodec.Stage.HAL_CONSUMED, lastStage());

        var other = request(epoch, 60_000);
        assertThrows(IllegalArgumentException.class, () -> tracker.counterpartConsumed(other));
    }

    @Test
    public void duplicateIdsDoNotEnqueueOrResendIncludingAfterAck() {
        var request = request(tracker.newEpoch(), 60_000);
        AtomicInteger offers = new AtomicInteger();
        assertTrue(tracker.accept(request, 0, () -> {
            offers.incrementAndGet();
            return true;
        }));
        assertFalse(tracker.accept(request, 1, () -> {
            offers.incrementAndGet();
            return true;
        }));
        tracker.idsQueued(request, "registry", "message", 2);
        tracker.appAck("registry", "message", 1);
        assertFalse(tracker.accept(request, 2, () -> {
            offers.incrementAndGet();
            return true;
        }));
        assertEquals(1, offers.get());
        assertFalse(tracker.canSend(request, 2));
    }

    @Test
    public void disconnectExpiresUnsentButSentOutcomeIsUnknownAndOldEpochCannotReplay() {
        UUID epoch = tracker.newEpoch();
        var unsent = request(epoch, 60_000);
        var sent = request(epoch, 60_000);
        tracker.accept(unsent, 0, () -> true);
        tracker.accept(sent, 0, () -> true);
        tracker.idsQueued(sent, "registry", "message", 2);
        tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.EXPIRED, receipts.get(receipts.size() - 2).stage());
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        tracker.newEpoch();
        assertFalse(tracker.accept(unsent, 100, () -> {
            fail("old session enqueued");
            return true;
        }));
        assertFalse(tracker.canSend(sent, 100));
    }

    @Test
    public void overflowRetainsReplayTombstonesUntilDeadlineAndAllowsFreshRequestsAfterExpiry() {
        UUID epoch = tracker.newEpoch();
        var first = request(epoch, 1000);
        var second = request(epoch, 1000);
        tracker.accept(first, 0, () -> true);
        tracker.accept(second, 0, () -> true);
        tracker.idsQueued(first, "registry", "one", 2);
        tracker.appAck("registry", "one", 1);
        assertFalse(tracker.accept(request(epoch, 1000), 1, () -> {
            fail("capacity overflow");
            return true;
        }));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, lastStage());
        assertFalse(tracker.accept(first, 1000, () -> {
            fail("expired replay");
            return true;
        }));
        assertTrue(tracker.accept(request(epoch, 2000), 1000, () -> true));
        assertFalse(tracker.canSend(second, 1000));
    }

    @Test
    public void timeoutAndAmbiguousSendFailureDoNotReportFailedDelivery() {
        UUID epoch = tracker.newEpoch();
        var request = request(epoch, 1000);
        tracker.accept(request, 0, () -> true);
        tracker.idsQueued(request, "registry", "one", 2);
        tracker.failed(request);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        var timeout = request(epoch, 1000);
        tracker.accept(timeout, 0, () -> true);
        tracker.idsQueued(timeout, "registry", "two", 2);
        tracker.expire(1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
    }

    @Test
    public void rejectedQueueDoesNotCreateAnAcceptedRequest() {
        UUID epoch = tracker.newEpoch();
        var request = request(epoch, 1000);
        assertFalse(tracker.accept(request, 0, () -> false));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, lastStage());
        assertFalse(tracker.canSend(request, 0));
        assertFalse(tracker.accept(request(epoch, 70_000), 0, () -> {
            fail("excessive deadline");
            return true;
        }));
    }

    @Test
    public void ackedRequestStillExpiresAndLateResponseCannotReviveIt() {
        var request = request(tracker.newEpoch(), 1000);
        tracker.accept(request, 0, () -> true);
        tracker.idsQueued(request, "clockface", "read", 101);
        tracker.appAck("clockface", "read", 1);
        assertTrue(tracker.expectsResponse("clockface", "read", 101, 999));
        tracker.appResponse("clockface", "read", 101, true, 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        assertFalse(tracker.expectsResponse("clockface", "read", 101, 1001));
        tracker.appResponse("clockface", "read", 101, true, 2000);
        tracker.appAck("clockface", "read", 2000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
    }

    @Test
    public void delayedAckCannotPromoteAnExpiredRequest() {
        var request = request(tracker.newEpoch(), 1000);
        tracker.accept(request, 0, () -> true);
        tracker.idsQueued(request, "registry", "read", 2);
        tracker.appAck("registry", "read", 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        tracker.appResponse("registry", "read", 2, true, 1001);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
    }

    @Test
    public void disconnectAfterAckMakesOutcomeUnknownAndDoesNotResend() {
        var request = request(tracker.newEpoch(), 1000);
        AtomicInteger sent = new AtomicInteger();
        tracker.accept(request, 0, () -> {
            sent.incrementAndGet();
            return true;
        });
        tracker.idsQueued(request, "clockface", "change", 102);
        tracker.appAck("clockface", "change", 1);
        tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        tracker.appResponse("clockface", "change", 102, true, 2);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        assertFalse(tracker.accept(request, 2, () -> {
            sent.incrementAndGet();
            return true;
        }));
        assertEquals(1, sent.get());
    }

    @Test
    public void failureAfterAckIsAmbiguousAndResponseBeforeDeadlineIsTerminal() {
        var epoch = tracker.newEpoch();
        var failed = request(epoch, 1000);
        tracker.accept(failed, 0, () -> true);
        tracker.idsQueued(failed, "registry", "one", 2);
        tracker.appAck("registry", "one", 1);
        tracker.failed(failed);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, lastStage());
        var complete = request(epoch, 1000);
        tracker.accept(complete, 0, () -> true);
        tracker.idsQueued(complete, "registry", "two", 2);
        tracker.appAck("registry", "two", 1);
        tracker.appResponse("registry", "two", 2, true, 999);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, lastStage());
        tracker.expire(1000);
        tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, lastStage());
    }

    @Test
    public void watchKeyCatalogAndStateAckStayTerminalAfterTimeoutAndDisconnect() {
        for (String topic : List.of(NativeAutoUnlockWire.KEY_TOPIC, NativePairedUnlockStatus.TOPIC)) {
            int type = topic.equals(NativeAutoUnlockWire.KEY_TOPIC)
                    ? NativeAutoUnlockWire.KEY_RESPONSE
                    : NativePairedUnlockStatus.REQUEST;
            assertTrue(NativeAutoUnlockWire.terminalAtAppAck(topic, type));
            assertFalse(NativeAutoUnlockWire.terminalAtAppAck(topic, type + 1));
            var command = request(tracker.newEpoch(), 1000);
            assertTrue(tracker.accept(command, 0, () -> true));
            tracker.idsQueued(command, topic, "catalog-or-state", OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            tracker.appAck(topic, "catalog-or-state", 10);
            int count = receipts.size();
            tracker.expire(1001);
            tracker.failed(command);
            tracker.disconnect();
            assertEquals(count, receipts.size());
            assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, lastStage());
        }
    }

    @Test
    public void oneWayRequestCompletesAtAppAckWithoutSpuriousUnknownExpiry() {
        var epoch = tracker.newEpoch();
        var oneWay = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, "SEND_BULLETIN:YWJj");
        assertTrue(tracker.accept(oneWay, 0, () -> true));
        tracker.idsQueued(
                oneWay, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "msg-1",
                OperationalRequestTracker.TERMINAL_AT_APP_ACK);
        tracker.appAck(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "msg-1", 10);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, lastStage());
        int countAfterAck = receipts.size();
        // Expiry, failure, and disconnect must NOT downgrade a one-way request to UNKNOWN.
        tracker.expire(2000);
        tracker.failed(oneWay);
        tracker.disconnect();
        assertEquals(countAfterAck, receipts.size());
        // Capacity eviction can reclaim expired one-way requests that completed at APP_ACK_RECEIVED.
        var freshEpoch = tracker.newEpoch();
        var a = new BridgeCommandCodec.Request(UUID.randomUUID(), freshEpoch, 1000, "SEND_BULLETIN:YWJj");
        var b = new BridgeCommandCodec.Request(UUID.randomUUID(), freshEpoch, 1000, "SEND_BULLETIN:ZGVm");
        assertTrue(tracker.accept(a, 0, () -> true));
        assertTrue(tracker.accept(b, 0, () -> true));
        tracker.idsQueued(
                a, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "m-a",
                OperationalRequestTracker.TERMINAL_AT_APP_ACK);
        tracker.appAck(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "m-a", 5);
        assertTrue(tracker.accept(
                new BridgeCommandCodec.Request(UUID.randomUUID(), freshEpoch, 2000, "SEND_BULLETIN:Z2hp"),
                1000,
                () -> true));
    }

    @Test
    public void terminalNotificationBurstWithin60sEvictsOldestTerminalEntriesWithoutRejecting() {
        List<BridgeCommandCodec.Status> burstReceipts = new ArrayList<>();
        var burstTracker = new OperationalRequestTracker(256, burstReceipts::add);
        UUID epoch = burstTracker.newEpoch();

        // Keep one pending two-way command and verify it is NEVER evicted by a 320-request terminal burst.
        var pinnedPending = request(epoch, 60_000);
        assertTrue(burstTracker.accept(pinnedPending, 0, () -> true));
        burstTracker.idsQueued(pinnedPending, "registry", "pinned-msg", 2);
        burstTracker.appAck("registry", "pinned-msg", 1); // still pending waiting for responseType=2

        for (int i = 0; i < 320; i++) {
            String cmd = (i % 2 == 0 ? "SEND_BULLETIN:YWJj" : "SEND_SECTION_INFO:YWJj");
            String topic = i % 2 == 0
                    ? IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE
                    : IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE;
            var req = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 60_000, cmd);
            assertTrue("Burst request #" + i + " must not be rejected", burstTracker.accept(req, 100 + i, () -> true));
            burstTracker.idsQueued(req, topic, "burst-" + i, OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            burstTracker.appAck(topic, "burst-" + i, 100 + i);
            assertEquals(
                    BridgeCommandCodec.Stage.APP_ACK_RECEIVED,
                    burstReceipts.get(burstReceipts.size() - 1).stage());
        }

        // Pinned pending request must still be intact and accept its response!
        assertTrue(burstTracker.expectsResponse("registry", "pinned-msg", 2, 1_000));
        burstTracker.appResponse("registry", "pinned-msg", 2, true, 1_000);
        assertEquals(
                BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED,
                burstReceipts.get(burstReceipts.size() - 1).stage());

        // When all slots are held by still-pending entries, new requests are still rejected.
        UUID fullEpoch = tracker.newEpoch();
        var p1 = request(fullEpoch, 60_000);
        var p2 = request(fullEpoch, 60_000);
        assertTrue(tracker.accept(p1, 0, () -> true));
        assertTrue(tracker.accept(p2, 0, () -> true));
        assertFalse(tracker.accept(request(fullEpoch, 60_000), 1, () -> {
            fail("must reject when all pending");
            return true;
        }));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, lastStage());

        // Once one entry reaches terminal FAILED or APP_ACK_RECEIVED(TERMINAL_AT_APP_ACK), a new request succeeds before deadline!
        tracker.failed(p1);
        assertEquals(BridgeCommandCodec.Stage.FAILED, lastStage());
        assertTrue(tracker.accept(request(fullEpoch, 60_000), 2, () -> true));
        assertTrue(tracker.canSend(p2, 2));
    }

    // --- OperationalSessionPolicy ---

    @Test
    public void physicalConfirmationOnlyAppliesToTheSameActivatedPair() {
        var activated = PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED;
        assertTrue(OperationalSessionPolicy.mayUseOperationalMode(activated, PAIR, PAIR, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(activated, PAIR, OTHER, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(activated, PAIR, null, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(activated, PAIR, PAIR, true));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(
                PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED, PAIR, PAIR, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(null, PAIR, PAIR, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(activated, "bad", "bad", false));
        assertThrows(
                IllegalStateException.class,
                () -> OperationalSessionPolicy.requireMatchingActivatedPair(null, PAIR));
    }

    @Test
    public void operationalInvocationCannotAlsoPairOrRecoverSmp() {
        var parsed = HalHostArguments.parse(
                new String[]{"--acknowledge-target", HalHostArguments.TARGET, "--operational-pairing", PAIR});
        assertEquals(PAIR, parsed.operationalPairing);
        assertFalse(parsed.commit);
        assertFalse(parsed.recovery);
        for (String forbidden : new String[]{"--commit-is-paired", "--recover-stale-smp"}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> HalHostArguments.parse(new String[]{
                        "--acknowledge-target", HalHostArguments.TARGET, forbidden, "--operational-pairing", PAIR
                    }));
        }
    }

    @Test
    public void nativeCompletionDoesNotRequireAnAdditionalOwnerCheckbox() {
        var complete = PairingSessionRecord.DurableState.OPERATIONAL_HEALTH_CONFIRMED;
        assertTrue(OperationalSessionPolicy.mayUseOperationalMode(complete, PAIR, null, false, true));
        assertTrue(OperationalSessionPolicy.mayUseOperationalMode(complete, PAIR, OTHER, false, true));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(complete, PAIR, null, true, true));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(complete, "bad", null, false, true));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(complete, PAIR, null, false, false));
        assertFalse(OperationalSessionPolicy.mayUseOperationalMode(complete, PAIR, null, false));
        for (var pending : new PairingSessionRecord.DurableState[]{
            PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED,
            PairingSessionRecord.DurableState.IS_SETUP_CONFIRMED,
            PairingSessionRecord.DurableState.PAIRED_SYNC_COMPLETE,
            PairingSessionRecord.DurableState.SETUP_COMPLETE,
            PairingSessionRecord.DurableState.CLOCK_VISIBLE_CONFIRMED
        }) {
            assertFalse(OperationalSessionPolicy.mayUseOperationalMode(pending, PAIR, null, false, true));
        }
    }

    @Test
    public void invalidAndDuplicateInvocationOptionsAreRejected() {
        for (String[] args : new String[][]{
            null,
            {},
            {"--acknowledge-target", "other"},
            {"--acknowledge-target", HalHostArguments.TARGET, "--operational-pairing"},
            {"--acknowledge-target", HalHostArguments.TARGET, "--operational-pairing", "1-1-1-1-1"},
            {"--acknowledge-target", HalHostArguments.TARGET, "--commit-is-paired", "--commit-is-paired"},
            {"--acknowledge-target", HalHostArguments.TARGET, "--unknown"},
            {
                "--acknowledge-target",
                HalHostArguments.TARGET,
                "--operational-pairing",
                PAIR,
                "--operational-pairing",
                OTHER
            }
        }) {
            assertThrows(IllegalArgumentException.class, () -> HalHostArguments.parse(args));
        }
    }

    @Test
    public void setupAndRecoveryInvocationsRemainAvailableExplicitly() {
        assertTrue(HalHostArguments.parse(
                        new String[]{"--acknowledge-target", HalHostArguments.TARGET, "--commit-is-paired"})
                .commit);
        assertTrue(HalHostArguments.parse(
                        new String[]{"--acknowledge-target", HalHostArguments.TARGET, "--recover-stale-smp"})
                .recovery);
    }

    @Test
    public void opticalInvocationCannotReuseOperationalPairOrRecoverSmp() {
        var parsed = HalHostArguments.parse(new String[]{
            "--acknowledge-target", HalHostArguments.TARGET, "--commit-is-paired", "--optical-pairing"
        });
        assertTrue(parsed.opticalPairing);
        assertTrue(parsed.commit);
        assertNull(parsed.operationalPairing);
        for (String[] tail : new String[][]{
            {"--optical-pairing", "--optical-pairing"},
            {"--recover-stale-smp", "--optical-pairing"},
            {"--optical-pairing", "--operational-pairing", PAIR}
        }) {
            String[] args = new String[tail.length + 2];
            args[0] = "--acknowledge-target";
            args[1] = HalHostArguments.TARGET;
            System.arraycopy(tail, 0, args, 2, tail.length);
            assertThrows(IllegalArgumentException.class, () -> HalHostArguments.parse(args));
        }
    }

    // --- WatchLinkPowerPolicy ---

    @Test
    public void iosModeSendsNothingWhileNothingIsOutstanding() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        for (long now = 0; now < 10 * 60_000L; now += 500) {
            assertEquals(Keepalive.NONE, keepalive.onQuietSlice(now, 0, -1, false));
        }
    }

    @Test
    public void iosModePollsOnlyAfterRetransmissionTimeoutWithoutProgress() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_000, 2, 7, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(2_500, 2, 7, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_000, 2, 7, false));
        // Poll now outstanding (transmit blocked): monitor timer, not another poll every slice.
        for (long now = 3_500; now < 15_000; now += 500) {
            assertEquals(Keepalive.NONE, keepalive.onQuietSlice(now, 2, 7, true));
        }
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(15_000, 2, 7, true));
    }

    @Test
    public void acknowledgementProgressRestartsTheRetransmissionTimer() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(0, 3, 4, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_500, 2, 5, false)); // Watch acked TxSeq 4
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(3_000, 2, 5, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_500, 2, 5, false));
        // Everything acked: silent again.
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(4_000, 0, -1, false));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(60_000, 0, -1, false));
    }

    @Test
    public void lostFinalIsRecoveredByMonitorTimeoutEvenWithNothingOutstanding() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(0, 0, -1, true));
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(11_999, 0, -1, true));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(12_000, 0, -1, true));
    }

    @Test
    public void nullModeFallsBackToLegacyCadence() {
        assertEquals(Mode.LEGACY, new ErtmKeepalive(null).mode());
        assertEquals(Mode.LEGACY, new LeScheduler(null).mode());
    }

    @Test
    public void legacyModeKeepsTheOld500msRrAnd3sPollCadence() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.LEGACY);
        List<Keepalive> sent = new ArrayList<>();
        for (long now = 3_000; now < 9_000; now += 500) {
            sent.add(keepalive.onQuietSlice(now, 0, -1, false));
        }
        assertEquals(12, sent.size());
        assertEquals(2, sent.stream().filter(k -> k == Keepalive.POLL).count());
        assertEquals(10, sent.stream().filter(k -> k == Keepalive.RECEIVER_READY).count());
        assertEquals(Keepalive.POLL, sent.get(0));
        assertEquals(Keepalive.POLL, sent.get(6));
    }

    @Test
    public void tenIdleMinutesCostNoFramesInsteadOfTwelveHundred() {
        ErtmKeepalive ios = new ErtmKeepalive(Mode.IOS);
        ErtmKeepalive legacy = new ErtmKeepalive(Mode.LEGACY);
        int iosFrames = 0;
        int legacyFrames = 0;
        for (long now = 0; now < 600_000L; now += 500) {
            if (ios.onQuietSlice(now, 0, -1, false) != Keepalive.NONE) {
                iosFrames++;
            }
            if (legacy.onQuietSlice(now, 0, -1, false) != Keepalive.NONE) {
                legacyFrames++;
            }
        }
        assertEquals(0, iosFrames);
        assertEquals(1200, legacyFrames);
    }

    @Test
    public void configuredModeRequiresAnExplicitValue() throws Exception {
        Path dir = Files.createTempDirectory("link-power");
        Path modeFile = dir.resolve(WatchLinkPowerPolicy.MODE_FILE);
        String property = WatchLinkPowerPolicy.MODE_PROPERTY;
        String previous = System.clearProperty(property);
        try {
            assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            assertNull(WatchLinkPowerPolicy.resolveMode(null));
            Files.writeString(modeFile, "legacy\n", StandardCharsets.US_ASCII);
            assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.resolveMode(dir));
            Files.writeString(modeFile, "ios-fixed-params", StandardCharsets.US_ASCII);
            assertEquals(Mode.IOS_FIXED_PARAMS, WatchLinkPowerPolicy.resolveMode(dir));
            System.setProperty(property, "ios");
            assertEquals(Mode.IOS, WatchLinkPowerPolicy.resolveMode(dir));
            System.setProperty(property, "default");
            assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            System.clearProperty(property);
            for (String value : List.of("default", "", "bogus")) {
                Files.writeString(modeFile, value, StandardCharsets.US_ASCII);
                assertNull(WatchLinkPowerPolicy.resolveMode(dir));
            }
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
            Files.deleteIfExists(modeFile);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void strategy3UsesIosByDefaultAndHonorsOverrides() {
        var strategy = PairingStrategyId.DIRECT_IPSEC_S3;
        assertEquals(Mode.IOS, WatchLinkPowerPolicy.forStrategy(strategy, null));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, WatchLinkPowerPolicy.forStrategy(strategy, mode));
        }
    }

    @Test
    public void strategy4RequiresOptInAndOtherStrategiesStayLegacy() {
        var strategy = PairingStrategyId.NETWORK_RELAY_S4;
        assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.forStrategy(strategy, null));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, WatchLinkPowerPolicy.forStrategy(strategy, mode));
        }
        for (PairingStrategyId legacy : new PairingStrategyId[]{
            PairingStrategyId.SIMULTANEOUS_S1, PairingStrategyId.SEQUENTIAL_S2, null
        }) {
            assertEquals(Mode.LEGACY, WatchLinkPowerPolicy.forStrategy(legacy, Mode.IOS));
        }
    }

    @Test
    public void iosValidatorMatchesBluetoothdRules() {
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 0, 400))); // 15-30 ms
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(WatchLinkPowerPolicy.IDLE));
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(WatchLinkPowerPolicy.ACTIVE));
        // min interval below 10 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(6, 24, 0, 400)));
        // max - min below 10 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(24, 24, 0, 400)));
        // peripheral latency above 4
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 5, 600)));
        // interval*(latency+1) above 2 s
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(300, 400, 4, 600)));
        // timeout above 6 s
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 0, 601)));
        // timeout below 3 * interval * (latency+1): 3*30ms*5 = 450 ms > 400 ms
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 4, 40)));
        assertTrue(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, 4, 45)));
        // spec range violations
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(24, 12, 0, 400)));
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(null));
    }

    @Test
    public void l2capUpdateRequestAcceptedWithinIosRulesAndAppliedByCaller() {
        byte[] acceptable = {0x12, 0x21, 8, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1}; // 15-30ms, 0, 4 s
        List<LeParameters> applied = new ArrayList<>();
        var replies = BluetoothLinkMaintenance.leSignalingReplies(acceptable, applied::add);
        assertEquals(1, replies.size());
        assertArrayEquals(new byte[]{0x13, 0x21, 2, 0, 0, 0}, replies.get(0));
        assertEquals(List.of(new LeParameters(12, 24, 0, 400)), applied);

        byte[] tooLazy = {0x12, 0x22, 8, 0, 12, 0, 24, 0, 9, 0, (byte) 0x90, 1}; // latency 9
        applied.clear();
        replies = BluetoothLinkMaintenance.leSignalingReplies(tooLazy, applied::add);
        assertArrayEquals(new byte[]{0x13, 0x22, 2, 0, 1, 0}, replies.get(0));
        assertTrue(applied.isEmpty());

        // Legacy (no consumer) still rejects everything.
        replies = BluetoothLinkMaintenance.leSignalingReplies(acceptable);
        assertArrayEquals(new byte[]{0x13, 0x21, 2, 0, 1, 0}, replies.get(0));
    }

    @Test
    public void linkLayerRequestRepliedPositivelyOnlyWithinIosRules() {
        byte[] event = {0x3e, 11, 6, 0x37, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1};
        byte[] reply = WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x37);
        assertArrayEquals(
                new byte[]{0x20, 0x20, 14, 0x37, 0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1, 0, 0, 0, 0}, reply);
        assertNull(WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x38));
        event[9] = 9; // latency 9: negative reply, unacceptable parameters
        byte[] rejection = WatchLinkPowerPolicy.remoteParameterRequestAnswer(event, 0x37);
        assertArrayEquals(new byte[]{0x21, 0x20, 3, 0x37, 0, 0x3b}, rejection);
        assertFalse(WatchLinkPowerPolicy.isRemoteParameterReply(rejection));
        assertTrue(WatchLinkPowerPolicy.isRemoteParameterReply(reply));
    }

    @Test
    public void connectionUpdateCommandEncodesHandleAndParameters() {
        assertArrayEquals(
                new byte[]{0x13, 0x20, 14, 0x41, 0, 0x30, 0, 0x3C, 0, 4, 0, (byte) 0xF4, 1, 0, 0, 0, 0},
                WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE));
    }

    @Test
    public void relaxesAfterIdleAndReturnsToActiveUnderBurst() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNull(scheduler.poll(19_999, 0x41, false));
        byte[] idle = scheduler.poll(20_000, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE), idle);
        assertNull(scheduler.poll(21_000, 0x41, false)); // one update in flight
        assertNotNull(scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 21_100));
        assertEquals(WatchLinkPowerPolicy.IDLE, scheduler.current());
        assertNull(scheduler.poll(30_000, 0x41, false));

        // A single notification does not wake the link up ...
        scheduler.frame(40_000);
        scheduler.frame(40_010);
        assertNull(scheduler.poll(40_020, 0x41, false));
        // ... a sustained burst does.
        for (int i = 0; i < 6; i++) {
            scheduler.frame(41_000 + i * 100);
        }
        byte[] active = scheduler.poll(41_600, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.ACTIVE), active);
        scheduler.onEvent(updateComplete(0, 0x41, 0x24, 0, 0x1F4), 42_000);
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
    }

    @Test
    public void forcedActivityHoldsActiveParameters() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        for (long now = 0; now < 120_000; now += 500) {
            assertNull(scheduler.poll(now, 0x41, true));
        }
        assertNull(scheduler.poll(139_000, 0x41, false));
        assertNotNull(scheduler.poll(140_000, 0x41, false));
    }

    @Test
    public void failedUpdateBacksOffInsteadOfRetryingEverySlice() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        assertNotNull(scheduler.onEvent(updateComplete(0x3b, 0x41, 0, 0, 0), 20_200));
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
        for (long now = 20_500; now < 140_000; now += 500) {
            assertNull(scheduler.poll(now, 0x41, false));
        }
        assertNotNull(scheduler.poll(140_200, 0x41, false));
    }

    @Test
    public void missingCompletionTimesOutAndBacksOff() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        for (long now = 20_500; now < 150_000; now += 500) {
            assertNull(scheduler.poll(now, 0x41, false));
        }
        assertNotNull(scheduler.poll(150_000, 0x41, false));
    }

    @Test
    public void peerAcceptedParametersBecomeTheIdleTarget() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        LeParameters watchWants = new LeParameters(12, 24, 2, 300);
        assertNull(scheduler.poll(0, 0x41, false));
        scheduler.peerAccepted(watchWants, 1_000);
        assertNotNull(scheduler.onEvent(updateComplete(0, 0x41, 20, 2, 300), 1_200));
        assertEquals(watchWants, scheduler.current());
        // Idle: already at the Watch's preference, nothing to send.
        assertNull(scheduler.poll(60_000, 0x41, false));
    }

    @Test
    public void newConnectionHandleRestartsFromCreationParameters() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 20_100);
        assertNull(scheduler.poll(30_000, 0x42, false));
        assertEquals(WatchLinkPowerPolicy.ACTIVE, scheduler.current());
        assertNull(scheduler.onEvent(updateComplete(0, 0x41, 0x3C, 4, 0x1F4), 30_100)); // stale handle ignored
    }

    @Test
    public void fixedAndLegacyModesNeverInitiateUpdates() {
        for (Mode mode : new Mode[]{Mode.LEGACY, Mode.IOS_FIXED_PARAMS}) {
            LeScheduler scheduler = new LeScheduler(mode);
            for (long now = 0; now < 300_000; now += 500) {
                assertNull(scheduler.poll(now, 0x41, false));
            }
        }
    }

    @Test
    public void informationFramesAreDistinguishedFromSupervisoryFrames() {
        assertTrue(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x02, 0x05, 1}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x01, 0x05}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(new byte[]{0x00}));
        assertFalse(WatchLinkPowerPolicy.isInformationFrame(null));
    }

    @Test
    public void operationalIosLinkWaitsTheRetransmissionTimeoutBeforeCopyingErtmFrames() {
        // A 4-frame image burst drains in ~1.3 s at 60 ms/latency 4; no copy before the 2 s ERTM timer.
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, true, 0L));
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, true, 600L));
        assertEquals(2_000L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS_FIXED_PARAMS, true, 600L));
        // Setup and the legacy rollback keep their proven cadence.
        assertEquals(0L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, false, 0L));
        assertEquals(600L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.IOS, false, 600L));
        assertEquals(600L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.LEGACY, true, 600L));
        assertEquals(0L, WatchLinkPowerPolicy.firstErtmRetransmitDelayMs(Mode.LEGACY, true, 0L));
    }

    @Test
    public void growingOutstandingWithSameOldestTxDoesNotResetRetransmissionTimer() {
        ErtmKeepalive keepalive = new ErtmKeepalive(Mode.IOS);
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(1_000, 1, 7, false));
        // More frames queued behind stalled TxSeq 7 must NOT reset progressMs.
        assertEquals(Keepalive.NONE, keepalive.onQuietSlice(2_500, 2, 7, false));
        assertEquals(Keepalive.POLL, keepalive.onQuietSlice(3_000, 3, 7, false));
    }

    @Test
    public void validatorRejectsNegativeLatencyAndRemoteRequestMasksHandleBits() {
        assertFalse(WatchLinkPowerPolicy.iosAcceptsPeerRequest(new LeParameters(12, 24, -1, 400)));
        byte[] eventWithReservedBits = {0x3e, 11, 6, 0x37, (byte) 0xF0, 12, 0, 24, 0, 0, 0, (byte) 0x90, 1};
        assertEquals(
                new LeParameters(12, 24, 0, 400),
                WatchLinkPowerPolicy.remoteParameterRequest(eventWithReservedBits, 0x37));
    }

    @Test
    public void peerAcceptedBeforeFirstPollBindsHandleAndFastBurstKeepsIdleTarget() {
        LeScheduler setupScheduler = new LeScheduler(Mode.IOS);
        LeParameters fastBurst = new LeParameters(12, 24, 0, 400); // 15-30 ms, latency 0
        // Accepted during setup before poll() was ever called.
        setupScheduler.peerAccepted(0x41, fastBurst, 1_000);
        assertNotNull(setupScheduler.onEvent(updateComplete(0, 0x41, 16, 0, 400), 1_200));
        assertEquals(fastBurst, setupScheduler.current());

        // Transferring into the operational scheduler preserves the negotiated state.
        LeScheduler operational = new LeScheduler(Mode.IOS);
        operational.adoptExistingConnection(setupScheduler, 0x41, 2_000);
        assertEquals(fastBurst, operational.current());
        // After 20 s of idle, the fast burst must still relax to IDLE rather than staying fast forever.
        byte[] idle = operational.poll(22_000, 0x41, false);
        assertArrayEquals(WatchLinkPowerPolicy.connectionUpdateCommand(0x41, WatchLinkPowerPolicy.IDLE), idle);
    }

    @Test
    public void commandSendFailureClearsPendingAndBacksOff() {
        LeScheduler scheduler = new LeScheduler(Mode.IOS);
        assertNull(scheduler.poll(0, 0x41, false));
        assertNotNull(scheduler.poll(20_000, 0x41, false));
        assertTrue(scheduler.hasPendingUpdate(20_100));
        scheduler.onCommandSendFailed(20_100);
        assertFalse(scheduler.hasPendingUpdate(20_100));
        assertNull(scheduler.poll(30_000, 0x41, false));
        assertNotNull(scheduler.poll(140_100, 0x41, false));
    }
}
