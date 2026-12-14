package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import org.junit.Test;

public class NativeNearbyGattTest {
    private static byte[] hex(String value) {
        return BridgeTestBytes.hex(value);
    }

    private static NativeNearbyGattDiscovery probe() {
        return new NativeNearbyGattDiscovery(true, 10000);
    }

    private static void discoverService(NativeNearbyGattDiscovery probe) {
        probe.start();
        assertArrayEquals(hex("08210030000328"), probe.accept(4, hex("0720003000"), 1).request());
    }

    private static byte[] receive(NativeNearbyGattExchange exchange, String hex) {
        return exchange.accept(4, BridgeTestBytes.hex(hex), 1).request();
    }

    private static byte[] subscribed(NativeNearbyGattExchange exchange) {
        exchange.start();
        receive(exchange, "0720003000");
        receive(exchange, "09152100182200cce349c57ba77a91cd43995bb1ad0baf");
        receive(exchange, "050123000229");
        receive(exchange, "0b0000");
        return receive(exchange, "13");
    }

    // --- NativeNearbyGattDiscovery ---

    @Test
    public void discoversNativeServiceAndCharacteristicWithoutAWriteOrSubscription() {
        try (var probe = probe()) {
            assertArrayEquals(hex("060100ffff0028ae045ddc43d3909342456749e080a49f"), probe.start());
            assertThrows(IllegalStateException.class, probe::start);
            assertArrayEquals(hex("08210030000328"), probe.accept(4, hex("0720003000"), 1).request());
            assertNull(probe.accept(4, hex("09152100182200cce349c57ba77a91cd43995bb1ad0baf"), 2).request());
            assertEquals("NATIVE_NEARBY_GATT_FOUND", probe.status());
        }
    }

    @Test
    public void leavesPeerServerTransactionsAndUnrelatedResponsesUntouched() {
        try (var probe = probe()) {
            probe.start();
            for (String packet : new String[]{"020001", "080100ffff0028", "1209000200", "1d010000", "0907", "010800000a"}) {
                assertNull(probe.accept(4, hex(packet), 1));
            }
            assertNull(probe.accept(0x40, hex("0720003000"), 1));
            assertEquals("WAITING_FOR_SERVICE", probe.status());
        }
        assertThrows(IllegalArgumentException.class, () -> new NativeNearbyGattDiscovery(false, 10000));
    }

    @Test
    public void paginatesDeclarationsAndStopsOnNativeAbsenceOrError() {
        try (var probe = probe()) {
            discoverService(probe);
            assertArrayEquals(hex("08220030000328"), probe.accept(4, hex("09072100022200002a"), 2).request());
            assertNull(probe.accept(4, hex("010822000a"), 3).request());
            assertEquals("NATIVE_NEARBY_GATT_ABSENT", probe.status());
        }
        try (var probe = probe()) {
            probe.start();
            probe.accept(4, hex("0106010005"), 1);
            assertEquals("NATIVE_NEARBY_GATT_ERROR_5", probe.status());
        }
    }

    @Test
    public void rejectsMalformedHandlesWidthsPropertiesAndMultipleServices() {
        for (String packet : new String[]{"0720002000", "0700003000", "072000300031004000", "07"}) {
            try (var probe = probe()) {
                probe.start();
                probe.accept(4, hex(packet), 1);
                assertEquals("NATIVE_NEARBY_GATT_REJECTED", probe.status());
            }
        }
        for (String packet : new String[]{
            "0915", "09072100022100002a", "09072000022200002a",
            "09152100102200cce349c57ba77a91cd43995bb1ad0baf"
        }) {
            try (var probe = probe()) {
                discoverService(probe);
                probe.accept(4, hex(packet), 2);
                assertEquals("NATIVE_NEARBY_GATT_REJECTED", probe.status());
            }
        }
    }

    @Test
    public void deadlineAndDisconnectPreventLateDiscoveryFromContinuing() {
        try (var probe = probe()) {
            probe.start();
            assertNull(probe.accept(4, hex("0720003000"), 10000).request());
            assertEquals("NATIVE_NEARBY_GATT_TIMEOUT", probe.status());
            assertNull(probe.accept(4, hex("0720003000"), 10001));
        }
        var probe = probe();
        probe.start();
        probe.poll(10000);
        assertEquals("NATIVE_NEARBY_GATT_TIMEOUT", probe.status());
        probe.close();
        assertNull(probe.accept(4, hex("0720003000"), 1));
    }

    // --- NativeNearbyGattExchange ---

    @Test
    public void chunksTheNativeLengthPrefixedRequestAtMtu23AndWaitsForEachAck() {
        byte[] payload = BridgeTestBytes.sequence(0, 241);
        try (var exchange = new NativeNearbyGattExchange(true, payload, 10000)) {
            var sent = new ByteArrayOutputStream();
            byte[] write = subscribed(exchange);
            while (write != null) {
                assertEquals(18, write[0]);
                assertEquals(0x22, write[1]);
                assertTrue(write.length <= 23);
                sent.writeBytes(Arrays.copyOfRange(write, 3, write.length));
                assertNull(exchange.poll(2));
                assertNull(exchange.accept(4, hex("1d090000"), 2));
                write = receive(exchange, "13");
            }
            assertEquals("REPLY", exchange.status());
            byte[] expected = new byte[243];
            expected[0] = (byte) 241;
            System.arraycopy(payload, 0, expected, 2, 241);
            assertArrayEquals(expected, sent.toByteArray());
            assertThrows(IllegalStateException.class, exchange::reply);
        }
    }

    @Test
    public void negotiatedMtuCoalescesAuthenticationWritesAndWaitsForEachAck() {
        for (int advertised : new int[]{185, 251, 517}) {
            byte[] payload = BridgeTestBytes.repeated(7, 241);
            try (var exchange = new NativeNearbyGattExchange(true, payload, 10000, true, 23, true)) {
                assertArrayEquals(hex("02fb00"), exchange.start());
                assertEquals("MTU", exchange.status());
                assertNull(exchange.accept(5, hex("03fb00"), 1));
                assertNull(exchange.accept(4, hex("1b220001"), 1));
                byte[] discovery =
                        exchange.accept(4, new byte[]{3, (byte) advertised, (byte) (advertised >>> 8)}, 1).request();
                assertEquals(6, discovery[0]);
                assertTrue(exchange.mtuExchanged());
                assertEquals(Math.min(251, advertised), exchange.mtu());
                receive(exchange, "0720003000");
                receive(exchange, "09152100182200cce349c57ba77a91cd43995bb1ad0baf");
                receive(exchange, "050123000229");
                byte[] write = receive(exchange, "0b0100");
                var sent = new ByteArrayOutputStream();
                int writes = 0;
                while (write != null) {
                    assertTrue(write.length <= Math.min(251, advertised));
                    sent.writeBytes(Arrays.copyOfRange(write, 3, write.length));
                    writes++;
                    assertNull(exchange.poll(2));
                    write = receive(exchange, "13");
                }
                assertEquals(advertised == 185 ? 2 : 1, writes);
                assertEquals("OPEN", exchange.status());
                byte[] expected = new byte[243];
                expected[0] = (byte) 241;
                System.arraycopy(payload, 0, expected, 2, 241);
                assertArrayEquals(expected, sent.toByteArray());
            }
        }
    }

    @Test
    public void reusedMtuSkipsNegotiationAndBoundsEveryChunk() {
        byte[] payload = BridgeTestBytes.repeated(7, 300);
        try (var exchange = new NativeNearbyGattExchange(true, payload, 10000, true, 251, false)) {
            var sent = new ByteArrayOutputStream();
            byte[] write = subscribed(exchange);
            int writes = 0;
            while (write != null) {
                assertTrue(write.length <= 251);
                sent.writeBytes(Arrays.copyOfRange(write, 3, write.length));
                writes++;
                write = receive(exchange, "13");
            }
            assertEquals(2, writes);
            assertEquals("OPEN", exchange.status());
            byte[] expected = new byte[302];
            expected[0] = 44;
            expected[1] = 1;
            System.arraycopy(payload, 0, expected, 2, 300);
            assertArrayEquals(expected, sent.toByteArray());
        }
    }

    @Test
    public void unsupportedMtuExchangeRetainsDefaultFramingButOtherErrorsReject() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7}, 10000, true, 23, true)) {
            exchange.start();
            assertEquals(6, receive(exchange, "0102000006")[0]);
            assertTrue(exchange.mtuExchanged());
            assertEquals(23, exchange.mtu());
        }
        for (String reply : new String[]{"031600", "030602", "03fb0000", "0102000005", "0102010006", "03"}) {
            try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7}, 10000, true, 23, true)) {
                exchange.start();
                assertNull(receive(exchange, reply));
                assertEquals("NATIVE_NEARBY_MTU_REJECTED", exchange.status());
                assertFalse(exchange.mtuExchanged());
            }
        }
    }

    @Test
    public void cancellationAndDeadlineDuringMtuExchangeDoNotStartDiscovery() {
        for (boolean cancel : new boolean[]{false, true}) {
            try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7}, 10000, true, 23, true)) {
                exchange.start();
                if (cancel) {
                    assertNull(exchange.finishConversation(1));
                }
                assertNull(exchange.accept(4, hex("03fb00"), cancel ? 2 : 10000).request());
                assertEquals(
                        cancel ? "NATIVE_NEARBY_CONVERSATION_CLOSED" : "NATIVE_NEARBY_DATA_TIMEOUT", exchange.status());
                // The valid negotiated bearer size still belongs to this connection after cancellation.
                assertTrue(exchange.mtuExchanged());
                assertEquals(251, exchange.mtu());
            }
        }
    }

    @Test
    public void peerMtuReductionBoundsLaterWritesWithoutIncreasingTheLimit() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[40], 10000, true, 251, false)) {
            exchange.limitMtu(23);
            exchange.limitMtu(185);
            assertEquals(23, exchange.mtu());
            assertEquals(23, subscribed(exchange).length);
        }
    }

    @Test
    public void reassemblesBoundedRepliesAndExposesThemOnlyAfterRestoreAcknowledgement() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000)) {
            subscribed(exchange);
            receive(exchange, "13");
            assertNull(receive(exchange, "1b220003"));
            assertArrayEquals(hex("1223000000"), receive(exchange, "1b220000070809"));
            assertThrows(IllegalStateException.class, exchange::reply);
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_RESPONSE_RECEIVED", exchange.status());
            assertArrayEquals(hex("070809"), exchange.reply());
            exchange.reply()[0] = 0;
            assertArrayEquals(hex("070809"), exchange.reply());
        }
    }

    @Test
    public void oversizedEmptyOverlongOrEarlyRepliesNeverBecomeResponses() {
        for (String packet : new String[]{"1b22000000", "1b22000110", "1b220001000708"}) {
            try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000)) {
                subscribed(exchange);
                receive(exchange, "13");
                receive(exchange, packet);
                receive(exchange, "13");
                assertEquals("NATIVE_NEARBY_DATA_REJECTED", exchange.status());
                assertThrows(IllegalStateException.class, exchange::reply);
            }
        }
        try (var exchange = new NativeNearbyGattExchange(true, new byte[50], 10000)) {
            subscribed(exchange);
            receive(exchange, "1b2200010007");
            receive(exchange, "13");
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_DATA_REJECTED", exchange.status());
        }
    }

    @Test
    public void rejectsUnencryptedAndUnboundedRequestsAndWipesClosedResponses() {
        for (int size : new int[]{0, 4097}) {
            assertThrows(
                    IllegalArgumentException.class, () -> new NativeNearbyGattExchange(true, new byte[size], 10000));
        }
        assertThrows(IllegalArgumentException.class, () -> new NativeNearbyGattExchange(false, new byte[]{7}, 10000));
        var exchange = new NativeNearbyGattExchange(true, new byte[]{7}, 10000);
        subscribed(exchange);
        receive(exchange, "13");
        receive(exchange, "1b2200010007");
        receive(exchange, "13");
        exchange.close();
        assertThrows(IllegalStateException.class, exchange::reply);
        assertNull(exchange.accept(4, hex("13"), 1));
    }

    @Test
    public void conversationCarriesSeveralMessagesWithoutRewritingTheSubscription() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000, true)) {
            subscribed(exchange);
            receive(exchange, "13");
            assertEquals("OPEN", exchange.status());
            assertNull(receive(exchange, "1b2200030007"));
            assertNull(exchange.takeReply());
            assertNull(receive(exchange, "1b2200080902000701"));
            assertArrayEquals(hex("070809"), exchange.takeReply());
            assertArrayEquals(hex("0701"), exchange.takeReply());
            assertNull(exchange.takeReply());
            assertArrayEquals(hex("1222000300070203"), exchange.sendNext(hex("070203"), 2));
            assertThrows(IllegalStateException.class, () -> exchange.sendNext(hex("0703"), 2));
            receive(exchange, "13");
            assertEquals("OPEN", exchange.status());
            assertArrayEquals(hex("1223000000"), exchange.finishConversation(3));
            assertEquals("RESTORE", exchange.status());
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED", exchange.status());
            assertThrows(IllegalStateException.class, () -> exchange.sendNext(hex("0704"), 4));
        }
    }

    @Test
    public void conversationWaitsForTheLastWriteAckBeforeExposingAnEarlyReplyOrClosing() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000, true)) {
            subscribed(exchange);
            receive(exchange, "1b220002000709");
            assertNull(exchange.takeReply());
            receive(exchange, "13");
            assertArrayEquals(hex("0709"), exchange.takeReply());
            exchange.sendNext(new byte[40], 2);
            assertNull(exchange.finishConversation(3));
            assertArrayEquals(hex("1223000000"), receive(exchange, "13"));
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED", exchange.status());
        }
    }

    @Test
    public void conversationBoundsQueuesMessagesWritesAndItsFixedDeadline() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000, true)) {
            subscribed(exchange);
            receive(exchange, "13");
            assertArrayEquals(hex("1223000000"), receive(exchange, "1b2200010007010007010007010007010007"));
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_DATA_REJECTED", exchange.status());
        }
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000, true)) {
            subscribed(exchange);
            receive(exchange, "13");
            for (int i = 0; i < 8; i++) {
                receive(exchange, "1b2200010007");
                assertArrayEquals(hex("07"), exchange.takeReply());
            }
            assertArrayEquals(hex("1223000000"), receive(exchange, "1b2200010007"));
        }
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7, 1}, 10000, true)) {
            subscribed(exchange);
            receive(exchange, "13");
            for (int i = 0; i < 3; i++) {
                exchange.sendNext(hex("07"), 2);
                receive(exchange, "13");
            }
            assertThrows(IllegalStateException.class, () -> exchange.sendNext(hex("07"), 3));
            assertArrayEquals(hex("1223000000"), exchange.poll(10000));
            receive(exchange, "13");
            assertEquals("NATIVE_NEARBY_DATA_TIMEOUT", exchange.status());
        }
    }

    @Test
    public void conversationDeadlineDuringAWriteDoesNotInterleaveAnotherAttRequest() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[40], 10000, true)) {
            subscribed(exchange);
            assertNull(exchange.poll(10000));
            assertNull(exchange.accept(4, hex("1b2200010007"), 10000).request());
            assertArrayEquals(hex("1223000000"), exchange.accept(4, hex("13"), 10001).request());
            exchange.accept(4, hex("13"), 10002);
            assertEquals("NATIVE_NEARBY_DATA_TIMEOUT", exchange.status());
        }
        try (var exchange = new NativeNearbyGattExchange(true, new byte[40], 10000, true)) {
            subscribed(exchange);
            assertNull(exchange.poll(12000));
            assertEquals("NATIVE_NEARBY_RESTORE_UNCONFIRMED", exchange.status());
        }
    }

    @Test
    public void conversationCancellationDuringDiscoverySendsNoMoreDiscoveryRequests() {
        try (var exchange = new NativeNearbyGattExchange(true, new byte[]{7}, 10000, true)) {
            exchange.start();
            assertNull(exchange.finishConversation(1));
            assertNull(receive(exchange, "0720003000"));
            assertEquals("NATIVE_NEARBY_CONVERSATION_CLOSED", exchange.status());
        }
    }

    // --- NativeNearbyGattProbeWire ---

    @Test
    public void opaqueCommandAndEventRequireTheExactRequestAndEpoch() {
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        byte[] payload = {7, 1, 2};
        try (var request = new NativeNearbyGattProbeWire.Request(id, epoch, 10000, payload);
                var parsed = NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(request))) {
            payload[1] = 9;
            assertArrayEquals(new byte[]{7, 1, 2}, parsed.data());
            assertEquals(id, parsed.id);
            assertEquals(epoch, parsed.epoch);
            assertEquals(10000, parsed.deadline);
            String event = NativeNearbyGattProbeWire.event(request, "NATIVE_NEARBY_RESPONSE_RECEIVED", new byte[]{7, 8});
            try (var result = NativeNearbyGattProbeWire.result(event, id, epoch)) {
                assertArrayEquals(new byte[]{7, 8}, result.data());
            }
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NativeNearbyGattProbeWire.result(event, UUID.randomUUID(), epoch));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> NativeNearbyGattProbeWire.result(event, id, UUID.randomUUID()));
            assertFalse(parsed.toString().contains(id.toString()));
        }
    }

    @Test
    public void malformedBoundsIdentitiesAndEventLengthsAreRejected() {
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        for (byte[] data : new byte[][]{new byte[0], new byte[]{7}, new byte[]{2, 1}, new byte[4097]}) {
            assertThrows(
                    IllegalArgumentException.class, () -> new NativeNearbyGattProbeWire.Request(id, epoch, 10000, data));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new NativeNearbyGattProbeWire.Request(id, epoch, -1, new byte[]{7, 1}));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.COMMAND + "a:b:c:d"));
        for (int size : new int[]{0, 34, 4097 + 115}) {
            String event = NativeNearbyGattProbeWire.EVENT + Base64.getEncoder().encodeToString(new byte[size]);
            assertThrows(IllegalArgumentException.class, () -> NativeNearbyGattProbeWire.result(event, id, epoch));
        }
    }

    @Test
    public void conversationCommandsAndSequencedContinuationsAreSeparateFromSingleReplies() {
        UUID id = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        byte[] data = {7, 1};
        try (var conversation = new NativeNearbyGattProbeWire.Request(id, epoch, 10000, data, true);
                var request = NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(conversation))) {
            assertTrue(request.conversation);
            assertTrue(NativeNearbyGattProbeWire.command(request).startsWith(NativeNearbyGattProbeWire.CONVERSATION));
            String event = NativeNearbyGattProbeWire.event(request, "NATIVE_NEARBY_MESSAGE_RECEIVED", data);
            try (var message = NativeNearbyGattProbeWire.result(event, id, epoch)) {
                assertArrayEquals(data, message.data());
            }
        }
        try (var single = new NativeNearbyGattProbeWire.Request(id, epoch, 10000, data);
                var request = NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.command(single))) {
            assertFalse(request.conversation);
        }
        for (byte[] payload : new byte[][]{{7, 2}, new byte[0]}) {
            try (var next = new NativeNearbyGattProbeWire.Continuation(id, epoch, 1, payload);
                    var parsed = NativeNearbyGattProbeWire.continuation(NativeNearbyGattProbeWire.next(next))) {
                assertEquals(id, parsed.id);
                assertEquals(epoch, parsed.epoch);
                assertEquals(1, parsed.sequence);
                assertArrayEquals(payload, parsed.data());
                assertFalse(parsed.toString().contains(id.toString()));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> NativeNearbyGattProbeWire.request(NativeNearbyGattProbeWire.next(next)));
            }
        }
        for (int sequence : new int[]{0, 5}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new NativeNearbyGattProbeWire.Continuation(id, epoch, sequence, data));
        }
        for (byte[] payload : new byte[][]{null, new byte[]{7}, new byte[]{2, 1}, new byte[4097]}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new NativeNearbyGattProbeWire.Continuation(id, epoch, 1, payload));
        }
        assertFalse(NativeNearbyGattProbeWire.isRequest(null));
        assertFalse(NativeNearbyGattProbeWire.isRequest(NativeNearbyGattProbeWire.NEXT));
    }
}
