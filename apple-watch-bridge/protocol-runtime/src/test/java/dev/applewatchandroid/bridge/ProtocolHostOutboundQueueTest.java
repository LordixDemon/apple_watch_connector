package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for structured {@link ProtocolHost#queueStructuredRequest} outbound routing,
 * coalescing, receipt preservation, and fail-closed validation across protected unlock,
 * native timers, Now Playing, SMS relay, and World Clock commands.
 */
public final class ProtocolHostOutboundQueueTest {

    @Test
    public void enrollmentQueuesOnlyAnAlreadySealedClassAProtobuf() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(1);
        byte[] sealed = AppleBinaryPropertyList.encode(Map.of("ekd", new byte[4], "sed", new byte[16]));
        String command = NativeAutoUnlockWire.SEALED_PREFLIGHT + Base64.getEncoder().encodeToString(sealed);
        try {
            var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                    BridgeClock.elapsedRealtime() + 60_000, command);
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(NativeAutoUnlockEnvelope.TOPIC, outbound.topic);
                assertEquals(NativeAutoUnlockEnvelope.PROTOBUF_TYPE, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                assertArrayEquals(sealed, outbound.payload);
            } finally {
                Arrays.fill(outbound.payload, (byte) 0);
            }
            assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.SEALED_PREFLIGHT
                    + Base64.getEncoder().encodeToString(NativeAutoUnlockWire.preflight(UUID.randomUUID()))));
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
            Arrays.fill(sealed, (byte) 0);
        }
    }

    @Test
    public void typedTimerRequestsUseNearbyExecuteAndPreserveTheOperationalRequestIdentity() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            String command = NativeTimerIntentCodec.command(
                    new NativeTimerIntentCodec.Request(
                            NativeTimerIntentCodec.Action.SEARCH, null, 0, null));
            var request = new BridgeCommandCodec.Request(
                    UUID.randomUUID(),
                    epoch,
                    BridgeClock.elapsedRealtime() + 60_000,
                    command);
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(IdsApplicationRoute.SIRI_DEVICE_SERVICE, outbound.topic);
                assertEquals(4, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                var value = (Map<?, ?>) ClockIntentEnvelope.decode(outbound.payload);
                assertEquals("HandleIntent", value.get("$class"));
                assertEquals(request.id(), UUID.fromString((String) value.get("aceId")));
            } finally {
                Arrays.fill(outbound.payload, (byte) 0);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void aMediaBurstLeavesRoomForUnrelatedCommands() {
        var tracker = new OperationalRequestTracker(1, ignored -> { });
        UUID epoch = tracker.newEpoch();
        var snapshot = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 61_000,
                NowPlayingCodec.SNAPSHOT + Base64.getEncoder().encodeToString(NowPlayingCodec.State.empty().encode()));
        assertTrue(tracker.accept(snapshot, 1000, () -> true));
        tracker.mediaConsumed(snapshot);
        var ping = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 61_000, "PING_WATCH");
        assertTrue(tracker.accept(ping, 1001, () -> true));
    }

    @Test
    public void aBlockedTransportRetainsOnlyNewestSnapshotWithoutDroppingAControlReply() {
        var epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            long deadline = BridgeClock.elapsedRealtime() + 60_000;
            var reply = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline,
                    NowPlayingCodec.RESULT + Base64.getEncoder().encodeToString(
                            AppleBinaryPropertyList.encode(Map.of("success", true))));
            ProtocolHost.queueStructuredRequest(reply, queue);
            ProtocolHost.OutboundAppMessage previous = null;
            for (int i = 0; i < 1000; i++) {
                var state = new NowPlayingCodec.State(
                        "40000000-0000-0000-0000-000000000004", "test.player", "Test player",
                        "Fixture track " + i, "Fixture artist", "Fixture album",
                        180000, 0, 1, 700000000 + i, List.of(1L, 2L, 5L), 0, 0, .5, new byte[]{1, 2, 3});
                var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, deadline,
                        NowPlayingCodec.SNAPSHOT + Base64.getEncoder().encodeToString(state.encode()));
                ProtocolHost.queueStructuredRequest(request, queue);
                assertEquals(2, queue.size());
                if (previous != null) {
                    assertFalse(ProtocolHost.OPERATIONAL_REQUESTS.canSend(
                            previous.request, BridgeClock.elapsedRealtime()));
                    assertArrayEquals(new byte[previous.payload.length], previous.payload);
                }
                previous = queue.stream()
                        .filter(m -> m.request.command().startsWith(NowPlayingCodec.SNAPSHOT))
                        .findFirst()
                        .orElseThrow();
                assertEquals("Fixture track " + i, NowPlayingCodec.State.decode(previous.payload).title());
            }
            assertEquals(reply, queue.remove().request);
            assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.canSend(reply, BridgeClock.elapsedRealtime()));
            assertEquals("Fixture track 999", NowPlayingCodec.State.decode(queue.remove().payload).title());
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void carrierResultsUseWatchDictionaryAndKeepOperationForAppReceipt() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(2);
        try {
            for (boolean sent : new boolean[]{true, false}) {
                String command = NativeSmsOutgoingCodec.resultCommand(UUID.randomUUID(), sent);
                var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                        BridgeClock.elapsedRealtime() + 60_000, command);
                ProtocolHost.queueStructuredRequest(request, queue);
                var outbound = queue.remove();
                try {
                    assertEquals(request, outbound.request);
                    assertEquals(IdsApplicationRoute.WATCH_SMS_SERVICE, outbound.topic);
                    assertEquals(-1, outbound.protobufType);
                    assertTrue(outbound.dataFrame);
                    assertArrayEquals(NativeSmsOutgoingCodec.resultPayload(command), outbound.payload);
                } finally {
                    Arrays.fill(outbound.payload, (byte) 0);
                }
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void typedSmsRequestKeepsReceiptIdentityAndUsesDictionaryService() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            var sms = new NativeSmsRelayCodec.Incoming(UUID.randomUUID(), "5550100", "5550199",
                    1793750400125L, "ca", "Synthetic SMS fixture");
            var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch,
                    BridgeClock.elapsedRealtime() + 60_000, NativeSmsRelayCodec.command(sms));
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(IdsApplicationRoute.WATCH_SMS_SERVICE, outbound.topic);
                assertEquals(-1, outbound.protobufType);
                assertTrue(outbound.dataFrame);
                assertArrayEquals(NativeSmsRelayCodec.incoming(sms), outbound.payload);
                assertTrue(ProtocolHost.OPERATIONAL_REQUESTS.canSend(request, BridgeClock.elapsedRealtime()));
            } finally {
                Arrays.fill(outbound.payload, (byte) 0);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void citiesUseNativePreferencesAndKeepDeliveryReceiptIdentity() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            String command = NativeWorldClockCodec.command(
                    List.of(new NativeWorldClockCodec.City("Test City", "UTC", "ZZ", "Test Region")));
            var request = new BridgeCommandCodec.Request(
                    UUID.randomUUID(),
                    epoch,
                    BridgeClock.elapsedRealtime() + 60_000,
                    command);
            ProtocolHost.queueStructuredRequest(request, queue);
            var outbound = queue.remove();
            try {
                assertEquals(request, outbound.request);
                assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, outbound.topic);
                assertEquals(0, outbound.protobufType);
                assertFalse(outbound.dataFrame);
                var message = PairedSyncCodec.decodeInbound(outbound.payload);
                try {
                    assertEquals(NativeWorldClockCodec.DOMAIN, message.domain);
                } finally {
                    message.destroy();
                }
            } finally {
                Arrays.fill(outbound.payload, (byte) 0);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }

    @Test
    public void weatherLocationsCommandRoutesToPreferencesServiceAndPreservesAnisettePayloads() {
        UUID epoch = ProtocolHost.OPERATIONAL_REQUESTS.newEpoch();
        var queue = new ArrayBlockingQueue<ProtocolHost.OutboundAppMessage>(4);
        try {
            String weatherCmd = NativeWeatherLocationsCodec.commandForCities(List.of(
                    new NativeWeatherLocationsCodec.City("Chicago", 41.8781, -87.6298, "America/Chicago")));
            var weatherReq = new BridgeCommandCodec.Request(
                    UUID.randomUUID(),
                    epoch,
                    BridgeClock.elapsedRealtime() + 60_000,
                    weatherCmd);
            ProtocolHost.queueStructuredRequest(weatherReq, queue);
            var weatherOut = queue.remove();
            assertEquals(weatherReq, weatherOut.request);
            assertEquals(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, weatherOut.topic);
            assertEquals(PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS, weatherOut.protobufType);
            assertFalse(weatherOut.dataFrame);
            assertEquals(0, weatherOut.payload.length);

            // Verify Anisette / auth-material commands keep non-null payload = new byte[0].
            for (String anisetteCmd : List.of(
                    WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE,
                    WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL)) {
                var anisetteReq = new BridgeCommandCodec.Request(
                        UUID.randomUUID(),
                        epoch,
                        BridgeClock.elapsedRealtime() + 60_000,
                        anisetteCmd);
                ProtocolHost.queueStructuredRequest(anisetteReq, queue);
                var anisetteOut = queue.remove();
                assertEquals(anisetteReq, anisetteOut.request);
                assertEquals(IdsApplicationRoute.ANISETTE_SERVICE, anisetteOut.topic);
                assertEquals(0, anisetteOut.protobufType);
                assertTrue(anisetteOut.dataFrame);
                assertEquals(0, anisetteOut.payload.length);
            }
        } finally {
            ProtocolHost.OPERATIONAL_REQUESTS.disconnect();
        }
    }
}
