package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class OperationalRequestTrackerTest {
    private final List<BridgeCommandCodec.Status> receipts = new ArrayList<>();
    private final OperationalRequestTracker tracker = new OperationalRequestTracker(2, receipts::add);
    private BridgeCommandCodec.Request request(UUID epoch, long deadline) {
        return new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline, "REQUEST_REGISTRY");
    }
    private BridgeCommandCodec.Stage last() { return receipts.get(receipts.size()-1).stage(); }

    @Test public void consumedMediaBurstCannotExhaustLedgerOrEvictAnOutstandingCommand() {
        UUID epoch=tracker.newEpoch();var command=request(epoch,60000);
        assertTrue(tracker.accept(command,0,()->true));
        String payload=NowPlayingCodec.SNAPSHOT+Base64.getEncoder().encodeToString(NowPlayingCodec.State.empty().encode());
        String result=NowPlayingCodec.RESULT+Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(Map.of("success",true)));
        for(int i=0;i<1000;i++) {
            var snapshot=new BridgeCommandCodec.Request(UUID.randomUUID(),epoch,60000,i%2==0?payload:result);
            assertTrue(tracker.accept(snapshot,1,()->true));tracker.mediaConsumed(snapshot);
            assertEquals(BridgeCommandCodec.Stage.HAL_CONSUMED,last());
        }
        assertTrue(tracker.canSend(command,1));
        assertFalse(tracker.accept(command,1,()->{fail("Duplicated outstanding command");return true;}));
        assertThrows(IllegalArgumentException.class,()->tracker.mediaSuperseded(command));
        assertTrue(tracker.canSend(command,1));
    }

    @Test public void inventoryPayloadCorrelationOnlyCompletesMatchingLiveDiagnosticCommand() {
        UUID epoch = tracker.newEpoch();
        var inventory = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000,
                SysdiagnoseArchiveInventory.COMMAND);
        tracker.accept(inventory, 0, () -> true);
        tracker.diagnosticInventoryResponse(inventory.id(), 1);
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, last());
        tracker.idsQueued(inventory, SysdiagnoseArchiveInventory.TOPIC, "inventory-ids", 7);
        tracker.diagnosticInventoryResponse(UUID.randomUUID(), 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, last());
        tracker.diagnosticInventoryResponse(inventory.id(), 2);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, last());
        int count = receipts.size();
        tracker.diagnosticInventoryResponse(inventory.id(), 3);
        assertEquals(count, receipts.size());
        var ordinary = request(epoch, 1000);
        tracker.accept(ordinary, 0, () -> true);
        tracker.idsQueued(ordinary, SysdiagnoseArchiveInventory.TOPIC, "wrong-command", 7);
        tracker.diagnosticInventoryResponse(ordinary.id(), 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, last());
    }

    @Test public void expiredOrDisconnectedInventoryCannotBeCompletedByLatePayload() {
        UUID epoch = tracker.newEpoch();
        var inventory = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000,
                SysdiagnoseArchiveInventory.COMMAND);
        tracker.accept(inventory, 0, () -> true);
        tracker.idsQueued(inventory, SysdiagnoseArchiveInventory.TOPIC, "inventory-ids", 7);
        tracker.diagnosticInventoryResponse(inventory.id(), 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        tracker.newEpoch();
        tracker.diagnosticInventoryResponse(inventory.id(), 1001);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
    }

    @Test public void inventoryPayloadCannotBypassExpectedTopicOrType() {
        for (boolean wrongTopic : new boolean[]{true, false}) {
            UUID epoch = tracker.newEpoch();
            var inventory = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000,
                    SysdiagnoseArchiveInventory.COMMAND);
            tracker.accept(inventory, 0, () -> true);
            tracker.idsQueued(inventory, wrongTopic ? "other-topic" : SysdiagnoseArchiveInventory.TOPIC,
                    "inventory-ids", wrongTopic ? 7 : 9);
            tracker.diagnosticInventoryResponse(inventory.id(), 2);
            assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, last());
        }
    }

    @Test public void onlyExactApplicationAckCorrelatesAndNeverMeansApplied() {
        var request = request(tracker.newEpoch(), 60_000);
        assertTrue(tracker.accept(request, 0, () -> true));
        assertEquals(BridgeCommandCodec.Stage.HAL_ACCEPTED, last());
        tracker.idsQueued(request, "registry", "actual-message", 2);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, last());
        tracker.appAck("other-topic", "actual-message", 1);
        tracker.appAck("registry", "other-message", 1);
        assertEquals(BridgeCommandCodec.Stage.IDS_QUEUED, last());
        tracker.appAck("registry", "actual-message", 1);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, last());
        tracker.appResponse("registry", "actual-message", 2, false, 2);
        tracker.appResponse("registry", "actual-message", 3, true, 2);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, last());
        tracker.appResponse("registry", "actual-message", 2, true, 2);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, last());
        assertFalse(Arrays.stream(BridgeCommandCodec.Stage.values()).anyMatch(s -> s.name().equals("APPLIED")));
    }

    @Test public void duplicateIdsDoNotEnqueueOrResendIncludingAfterAck() {
        var request = request(tracker.newEpoch(), 60_000);
        AtomicInteger offers = new AtomicInteger();
        assertTrue(tracker.accept(request, 0, () -> { offers.incrementAndGet(); return true; }));
        assertFalse(tracker.accept(request, 1, () -> { offers.incrementAndGet(); return true; }));
        tracker.idsQueued(request, "registry", "message", 2);
        tracker.appAck("registry", "message", 1);
        assertFalse(tracker.accept(request, 2, () -> { offers.incrementAndGet(); return true; }));
        assertEquals(1, offers.get());
        assertFalse(tracker.canSend(request, 2));
    }

    @Test public void disconnectExpiresUnsentButSentOutcomeIsUnknownAndOldEpochCannotReplay() {
        UUID epoch = tracker.newEpoch();
        var unsent = request(epoch, 60_000); var sent = request(epoch, 60_000);
        tracker.accept(unsent, 0, () -> true); tracker.accept(sent, 0, () -> true);
        tracker.idsQueued(sent, "registry", "message", 2);
        tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.EXPIRED, receipts.get(receipts.size()-2).stage());
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        tracker.newEpoch();
        assertFalse(tracker.accept(unsent, 100, () -> { fail("old session enqueued"); return true; }));
        assertFalse(tracker.canSend(sent, 100));
    }

    @Test public void overflowRetainsReplayTombstonesUntilDeadlineAndAllowsFreshRequestsAfterExpiry() {
        UUID epoch = tracker.newEpoch();
        var first = request(epoch, 1000); var second = request(epoch, 1000);
        tracker.accept(first, 0, () -> true); tracker.accept(second, 0, () -> true);
        tracker.idsQueued(first, "registry", "one", 2); tracker.appAck("registry", "one", 1);
        assertFalse(tracker.accept(request(epoch, 1000), 1, () -> { fail("capacity overflow"); return true; }));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, last());
        assertFalse(tracker.accept(first, 1000, () -> { fail("expired replay"); return true; }));
        assertTrue(tracker.accept(request(epoch, 2000), 1000, () -> true));
        assertFalse(tracker.canSend(second, 1000));
    }

    @Test public void timeoutAndAmbiguousSendFailureDoNotReportFailedDelivery() {
        UUID epoch = tracker.newEpoch();
        var request = request(epoch, 1000); tracker.accept(request, 0, () -> true);
        tracker.idsQueued(request, "registry", "one", 2);
        tracker.failed(request);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        var timeout = request(epoch, 1000); tracker.accept(timeout, 0, () -> true);
        tracker.idsQueued(timeout, "registry", "two", 2); tracker.expire(1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
    }

    @Test public void rejectedQueueDoesNotCreateAnAcceptedRequest() {
        UUID epoch = tracker.newEpoch(); var request = request(epoch, 1000);
        assertFalse(tracker.accept(request, 0, () -> false));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, last());
        assertFalse(tracker.canSend(request, 0));
        assertFalse(tracker.accept(request(epoch, 70_000), 0, () -> { fail("excessive deadline"); return true; }));
    }

    @Test public void ackedRequestStillExpiresAndLateResponseCannotReviveIt() {
        var request = request(tracker.newEpoch(), 1000);
        tracker.accept(request, 0, () -> true); tracker.idsQueued(request, "clockface", "read", 101);
        tracker.appAck("clockface", "read", 1);
        assertTrue(tracker.expectsResponse("clockface", "read", 101, 999));
        tracker.appResponse("clockface", "read", 101, true, 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        assertFalse(tracker.expectsResponse("clockface", "read", 101, 1001));
        tracker.appResponse("clockface", "read", 101, true, 2000);
        tracker.appAck("clockface", "read", 2000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
    }

    @Test public void delayedAckCannotPromoteAnExpiredRequest() {
        var request = request(tracker.newEpoch(), 1000);
        tracker.accept(request, 0, () -> true); tracker.idsQueued(request, "registry", "read", 2);
        tracker.appAck("registry", "read", 1000);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        tracker.appResponse("registry", "read", 2, true, 1001);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
    }

    @Test public void disconnectAfterAckMakesOutcomeUnknownAndDoesNotResend() {
        var request = request(tracker.newEpoch(), 1000);
        AtomicInteger sent = new AtomicInteger();
        tracker.accept(request, 0, () -> { sent.incrementAndGet(); return true; });
        tracker.idsQueued(request, "clockface", "change", 102); tracker.appAck("clockface", "change", 1);
        tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        tracker.appResponse("clockface", "change", 102, true, 2);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        assertFalse(tracker.accept(request, 2, () -> { sent.incrementAndGet(); return true; }));
        assertEquals(1, sent.get());
    }

    @Test public void failureAfterAckIsAmbiguousAndResponseBeforeDeadlineIsTerminal() {
        var epoch = tracker.newEpoch(); var failed = request(epoch, 1000);
        tracker.accept(failed, 0, () -> true); tracker.idsQueued(failed, "registry", "one", 2);
        tracker.appAck("registry", "one", 1); tracker.failed(failed);
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, last());
        var complete = request(epoch, 1000); tracker.accept(complete, 0, () -> true);
        tracker.idsQueued(complete, "registry", "two", 2);
        tracker.appAck("registry", "two", 1); tracker.appResponse("registry", "two", 2, true, 999);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, last());
        tracker.expire(1000); tracker.disconnect();
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED, last());
    }

    @Test public void watchKeyCatalogAndStateAckStayTerminalAfterTimeoutAndDisconnect() {
        for (String topic : java.util.List.of(NativeAutoUnlockWire.KEY_TOPIC, NativePairedUnlockStatus.TOPIC)) {
            int type = topic.equals(NativeAutoUnlockWire.KEY_TOPIC)
                    ? NativeAutoUnlockWire.KEY_RESPONSE : NativePairedUnlockStatus.REQUEST;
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
            assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, last());
        }
    }

    @Test public void oneWayRequestCompletesAtAppAckWithoutSpuriousUnknownExpiry() {
        var epoch = tracker.newEpoch();
        var oneWay = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, "SEND_BULLETIN:YWJj");
        assertTrue(tracker.accept(oneWay, 0, () -> true));
        tracker.idsQueued(oneWay, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "msg-1", OperationalRequestTracker.TERMINAL_AT_APP_ACK);
        tracker.appAck(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "msg-1", 10);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, last());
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
        tracker.idsQueued(a, IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "m-a", OperationalRequestTracker.TERMINAL_AT_APP_ACK);
        tracker.appAck(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE, "m-a", 5);
        assertTrue(tracker.accept(new BridgeCommandCodec.Request(UUID.randomUUID(), freshEpoch, 2000, "SEND_BULLETIN:Z2hp"), 1000, () -> true));
    }

    @Test public void terminalNotificationBurstWithin60sEvictsOldestTerminalEntriesWithoutRejecting() {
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
            assertTrue("Burst request #" + i + " must not be rejected",
                    burstTracker.accept(req, 100 + i, () -> true));
            burstTracker.idsQueued(req, topic, "burst-" + i, OperationalRequestTracker.TERMINAL_AT_APP_ACK);
            burstTracker.appAck(topic, "burst-" + i, 100 + i);
            assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED,
                    burstReceipts.get(burstReceipts.size() - 1).stage());
        }

        // Pinned pending request must still be intact and accept its response!
        assertTrue(burstTracker.expectsResponse("registry", "pinned-msg", 2, 1_000));
        burstTracker.appResponse("registry", "pinned-msg", 2, true, 1_000);
        assertEquals(BridgeCommandCodec.Stage.APP_RESPONSE_RECEIVED,
                burstReceipts.get(burstReceipts.size() - 1).stage());

        // When all slots are held by still-pending entries, new requests are still rejected.
        UUID fullEpoch = tracker.newEpoch();
        var p1 = request(fullEpoch, 60_000);
        var p2 = request(fullEpoch, 60_000);
        assertTrue(tracker.accept(p1, 0, () -> true));
        assertTrue(tracker.accept(p2, 0, () -> true));
        assertFalse(tracker.accept(request(fullEpoch, 60_000), 1, () -> { fail("must reject when all pending"); return true; }));
        assertEquals(BridgeCommandCodec.Stage.REJECTED, last());

        // Once one entry reaches terminal FAILED or APP_ACK_RECEIVED(TERMINAL_AT_APP_ACK), a new request succeeds before deadline!
        tracker.failed(p1);
        assertEquals(BridgeCommandCodec.Stage.FAILED, last());
        assertTrue(tracker.accept(request(fullEpoch, 60_000), 2, () -> true));
        assertTrue(tracker.canSend(p2, 2));
    }
}
