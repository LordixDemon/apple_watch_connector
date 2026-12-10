package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.UUID;

public final class WorldClockSourceIpcTest {
    @Test
    public void sourceOnlyAcceptsTheRequestedReadInTheCurrentEpoch() {
        var request =
                new BridgeCommandCodec.Request(
                        UUID.randomUUID(), UUID.randomUUID(), 10000, WorldClockSourceIpc.COMMAND);
        byte[] xml =
                "<map><int name=\"number_of_cities\" value=\"0\"/></map>"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] reply = WorldClockSourceIpc.encode(request, xml);
        assertArrayEquals(xml, WorldClockSourceIpc.decode(reply, request.id(), request.epoch()));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldClockSourceIpc.decode(reply, UUID.randomUUID(), request.epoch()));
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldClockSourceIpc.decode(reply, request.id(), UUID.randomUUID()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        WorldClockSourceIpc.encode(
                                request, new byte[WorldClockSourceIpc.MAX_XML + 1]));
        assertFalse(
                OperationalCommandPolicy.isAllowed(
                        WorldClockSourceIpc.COMMAND + ":/data/other-app"));
    }

    @Test
    public void localCompletionCannotClaimWatchDeliveryOrCompleteAnotherCommand() {
        var statuses = new java.util.ArrayList<BridgeCommandCodec.Status>();
        var tracker = new OperationalRequestTracker(4, statuses::add);
        var epoch = tracker.newEpoch();
        var request =
                new BridgeCommandCodec.Request(
                        UUID.randomUUID(), epoch, 10000, WorldClockSourceIpc.COMMAND);
        assertTrue(tracker.accept(request, 0, () -> true));
        tracker.clockLocalConsumed(request);
        assertEquals(
                BridgeCommandCodec.Stage.HAL_CONSUMED, statuses.get(statuses.size() - 1).stage());
        assertFalse(tracker.canSend(request, 1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        tracker.clockLocalConsumed(
                                new BridgeCommandCodec.Request(
                                        request.id(), epoch, 10000, "PING_WATCH")));
    }
}
