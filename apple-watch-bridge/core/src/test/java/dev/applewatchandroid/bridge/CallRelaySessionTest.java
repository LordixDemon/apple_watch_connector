package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.InflaterInputStream;
import org.junit.Test;

public class CallRelaySessionTest {
    private final UUID sessionCallId = UUID.randomUUID();
    private final UUID dialId = UUID.fromString("abc00000-0000-4000-a000-000000000001");
    private final String dialNativeId = "ABC00000-0000-4000-A000-000000000001";
    private final long dialNow = 1_800_000_000_000L;
    private final UUID nativeCall = UUID.randomUUID();
    private final UUID nativePeer = UUID.randomUUID();

    private CallRelayCodec.Call sessionCall(int state) {
        return new CallRelayCodec.Call(
                sessionCallId,
                state,
                "Synthetic caller",
                "5550100",
                "com.apple.coretelephony",
                "Android",
                false,
                1_700_000_000_000L,
                state == 1 ? 1_700_000_001_000L : 0,
                true,
                true,
                false);
    }

    private CallRelayCodec.Call dialCall(int state) {
        return new CallRelayCodec.Call(
                dialId,
                state,
                "",
                "5550100",
                CallRelayCodec.TELEPHONY_PROVIDER,
                "Android",
                true,
                dialNow,
                0,
                false,
                true,
                false);
    }

    private byte[] dial(String number, String raw, String provider, long sent) {
        return new CallProtoWire.Pb()
                .integer(1, 2)
                .text(2, dialNativeId)
                .text(3, raw)
                .integer(39, 0)
                .integer(24, 1)
                .bytes(33, new CallProtoWire.Pb().integer(1, 2).text(2, number).data())
                .bytes(38, new CallProtoWire.Pb().text(1, provider).data())
                .decimal(22, sent / 1000.0)
                .data();
    }

    private byte[] dial(long sent) {
        return dial("5550100", "5550100", CallRelayCodec.TELEPHONY_PROVIDER, sent);
    }

    private byte[] endDial() {
        return new CallProtoWire.Pb().integer(1, 9).text(2, dialId.toString()).data();
    }

    private byte[] watchDial() {
        return new CallProtoWire.Pb()
                .integer(1, 2)
                .text(2, dialNativeId)
                .text(3, "5550100")
                .bytes(33, new CallProtoWire.Pb().integer(1, 2).text(2, "5550100").data())
                .bytes(38, new CallProtoWire.Pb().text(1, CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22, dialNow / 1000.0)
                .data();
    }

    private byte[] incomingNativeCall() {
        return CallRelayCodec.incoming(
                new CallRelayCodec.Call(
                        nativeCall,
                        4,
                        "Test",
                        "5550100",
                        CallRelayCodec.TELEPHONY_PROVIDER,
                        "Android",
                        false,
                        1,
                        0,
                        false,
                        false,
                        false),
                2);
    }

    private byte[] mediaDial(long now, boolean offer) {
        return mediaDial(now, offer ? CallMediaNegotiationCodec.opusBlob(42) : null);
    }

    private byte[] mediaDial(long now, byte[] offer) {
        var dial = new CallProtoWire.Pb()
                .integer(1, 2)
                .text(2, nativeCall.toString())
                .text(3, "5550100")
                .bytes(33, new CallProtoWire.Pb().integer(1, 2).text(2, "5550100").data())
                .bytes(38, new CallProtoWire.Pb().text(1, CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22, now / 1000.0);
        if (offer != null) {
            dial.bytes(37, new CallProtoWire.Pb().bytes(2, offer).data());
        }
        return dial.data();
    }

    private static byte[] control(int type, UUID id) {
        var p = new CallProtoWire.Pb().integer(1, type);
        if (id != null) {
            p.text(2, id.toString());
        }
        return p.data();
    }

    private static long type(byte[] message) {
        return CallProtoWire.Proto.parse(message).integer(1, -1);
    }

    private static CallProtoWire.Proto message(CallRelaySession.Output output, int nativeType) {
        return CallProtoWire.Proto.parse(
                output.messages().stream().filter(m -> type(m) == nativeType).findFirst().orElseThrow());
    }

    private static Map<?, ?> dictionary(CallRelayNativeSession.Frame frame) {
        return (Map<?, ?>) AppleBinaryPropertyList.decode(frame.payload());
    }

    private static void assertPairedSessionAccept(Map<?, ?> map) {
        // Native watchOS 10 accepts advertise these independently of their CSD context.
        assertArrayEquals(new byte[0], (byte[]) map.get("b"));
        assertEquals(true, map.get("mi"));
        assertEquals(true, map.get("sqr"));
        assertEquals(true, map.get("cc"));
    }

    private static byte[] response(Map<?, ?> invite, UUID participant, byte[] context) {
        return AppleBinaryPropertyList.encode(
                Map.of("v", 5L, "s", invite.get("s"), "p", participant.toString(), "c", context));
    }

    // --- CallRelaySession ---

    @Test
    public void nativeRingingStateMustNotBeReplacedWithDisconnecting() {
        // 21S71 CSDRelayCall initializes incoming calls to 4; TUStringForCallStatus names 5 Disconnecting.
        var output = new CallRelaySession().update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(4))), 1);
        assertTrue(output.messages().stream().anyMatch(m -> type(m) == 1));
        byte[] reset = output.messages().stream().filter(m -> type(m) == 23).findFirst().orElseThrow();
        var state = CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(reset).bytes(14));
        assertEquals(4, state.integer(2, -1));
        assertEquals(4, CallRelayCodec.INCOMING);
    }

    @Test
    public void repeatedPhoneContextReadsDuringCallRemovalDoNotRecreateEndedCall() {
        var session = new CallRelaySession();
        session.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING))), 1);
        var ended = session.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.ENDED))), 2);
        assertTrue(ended.messages().stream().anyMatch(message -> type(message) == 6));
        for (int i = 0; i < 5; i++) {
            var reply = session.receive(control(28, null), "open-" + i, 3 + i);
            assertEquals(List.of(33L, 23L), reply.messages().stream().map(CallRelaySessionTest::type).toList());
            assertNull(CallProtoWire.Proto.parse(reply.messages().get(1)).field(14));
            assertNull(reply.control());
        }
    }

    @Test
    public void contextAdvertisesTheNativeSystemTelephonyProvider() {
        // 21S71 -[TUCallProvider isTelephonyProvider] compares this exact identifier.
        var context = CallProtoWire.Proto.parse(CallRelayCodec.context(new CallRelayCodec.Snapshot(true, List.of()), 1));
        var provider = CallProtoWire.Proto.parse(context.bytes(35));
        assertEquals("com.apple.coretelephony", provider.text(1, ""));
    }

    @Test
    public void connectedDateUsesAppleReferenceDateButEnvelopeTimeRemainsUnix() {
        var active = sessionCall(CallRelayCodec.ACTIVE);
        var state = CallProtoWire.Proto.parse(
                CallRelayCodec.state(
                        new CallRelayCodec.Snapshot(true, List.of(active)), false, 1_700_000_005_000L, UUID::toString));
        var model = CallProtoWire.Proto.parse(state.bytes(14));
        assertEquals(721_692_801.0, model.decimal(11, -1), 0);
        assertEquals(1_700_000_005.0, state.decimal(22, -1), 0);
        var ringing = CallProtoWire.Proto.parse(
                CallRelayCodec.incoming(sessionCall(CallRelayCodec.INCOMING), 1_700_000_005_000L));
        assertEquals(1_700_000_000.0, ringing.decimal(21, -1), 0);
    }

    @Test
    public void omittedNativeMuteBooleanMeansUnmute() {
        byte[] message = new CallProtoWire.Pb().integer(1, 38).text(2, sessionCallId.toString()).data();
        assertEquals(Boolean.FALSE, CallRelayCodec.control(message).muted());
    }

    @Test
    public void androidCallingAppsUseThePhoneRelayAdapterAndKeepTheirLabel() {
        var appCall = new CallRelayCodec.Call(
                sessionCallId, 4, "Synthetic caller", "5550100", "example.calling.app", "Calling app",
                false, 1, 0, false, false, false);
        var incoming = CallProtoWire.Proto.parse(CallRelayCodec.incoming(appCall, 1));
        var provider = CallProtoWire.Proto.parse(incoming.bytes(38));
        assertEquals("com.apple.coretelephony", provider.text(1, ""));
        assertEquals("Calling app", provider.text(2, ""));
        var state = CallProtoWire.Proto.parse(
                CallRelayCodec.state(new CallRelayCodec.Snapshot(true, List.of(appCall)), true, 1, UUID::toString));
        var call = CallProtoWire.Proto.parse(state.bytes(14));
        assertEquals("com.apple.coretelephony", CallProtoWire.Proto.parse(call.bytes(20)).text(1, ""));
        assertEquals(sessionCallId.toString(), call.text(1, ""));
    }

    @Test
    public void nativeIncomingUsesPhoneContinuityDataSchemaAndExplicitAudioLimit() {
        assertEquals(
                IdsUtunConnectionName.PROTECTION_CLASS_D,
                IdsApplicationRoute.forTopic(CallRelayCodec.TOPIC).idsProtectionClass);
        var p = CallProtoWire.Proto.parse(
                CallRelayCodec.incoming(sessionCall(CallRelayCodec.INCOMING), 1_700_000_002_000L));
        assertEquals(1, p.integer(1, -1));
        assertEquals(sessionCallId.toString(), p.text(2, ""));
        assertEquals(3, p.integer(18, -1));
        assertEquals(1, p.integer(24, -1));
        assertEquals("5550100", CallProtoWire.Proto.parse(p.bytes(33)).text(2, ""));
        assertEquals(1_700_000_000.0, p.decimal(21, 0), 0.0);
        assertEquals(1_700_000_002.0, p.decimal(22, 0), 0.0);
    }

    @Test
    public void snapshotRoundTripRejectsForeignShapeAndDuplicateCallIdentity() {
        var snapshot = new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING)));
        assertEquals(snapshot, CallRelayCodec.Snapshot.decode(snapshot.encode()));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CallRelayCodec.Snapshot(
                        true, List.of(sessionCall(CallRelayCodec.INCOMING), sessionCall(1))));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.Snapshot.decode(AppleBinaryPropertyList.encode(Map.of("calls", List.of()))));
    }

    @Test
    public void genuineAndroidTransitionsRingOnceThenConnectAndEnd() {
        var s = new CallRelaySession();
        var ring = new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING)));
        assertTrue(s.update(ring, 1).messages().stream().anyMatch(m -> type(m) == 1));
        assertTrue(s.update(ring, 2).messages().isEmpty());
        assertTrue(s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(1))), 3)
                .messages()
                .stream()
                .anyMatch(m -> type(m) == 8));
        assertTrue(s.update(new CallRelayCodec.Snapshot(true, List.of()), 4)
                .messages()
                .stream()
                .anyMatch(m -> type(m) == 6));
        assertNull(s.receive(control(9, sessionCallId), "late-control", 5).control());
    }

    @Test
    public void firstObservedActiveCallUsesNativeResetToCreateMissingWatchCall() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), 1);
        var active = new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.ACTIVE)));
        var output = s.update(active, 2);
        assertTrue(output.messages().stream().anyMatch(m -> type(m) == 23));
        assertFalse(output.messages().stream().anyMatch(m -> type(m) == 1 || type(m) == 3));
        byte[] reset = output.messages().stream().filter(m -> type(m) == 23).findFirst().orElseThrow();
        assertEquals(
                CallRelayCodec.ACTIVE,
                CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(reset).bytes(14)).integer(2, -1));
        assertTrue(s.update(active, 3).messages().isEmpty());
        assertArrayEquals(
                control(9, sessionCallId), s.receive(control(9, sessionCallId), "end-observed-call", 4).control());
    }

    @Test
    public void firstObservedHeldCallAlsoCreatesMissingWatchCall() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), 1);
        var output = s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.HELD))), 2);
        assertTrue(output.messages().stream().anyMatch(m -> type(m) == 23));
        assertFalse(output.messages().stream().anyMatch(m -> type(m) == 1 || type(m) == 3));
    }

    @Test
    public void normallyAnnouncedCallDoesNotResetWhenAnswered() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING))), 1);
        var output = s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.ACTIVE))), 2);
        assertTrue(output.messages().stream().anyMatch(m -> type(m) == 8));
        assertTrue(output.messages().stream().anyMatch(m -> type(m) == 26));
        assertFalse(output.messages().stream().anyMatch(m -> type(m) == 23));
    }

    @Test
    public void controlsRequireCurrentCallAndCannotReplayWithinEpoch() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING))), 1);
        byte[] message = control(9, sessionCallId);
        assertArrayEquals(message, s.receive(message, "message-1", 2).control());
        assertNull(s.receive(message, "message-1", 3).control());
        assertNull(s.receive(control(9, UUID.randomUUID()), "message-2", 4).control());
        assertEquals(2, s.receive(control(28, null), "context-request", 5).messages().size());
    }

    @Test
    public void malformedOrAmbiguousControlNeverBecomesAndroidAction() {
        byte[] repeated = new CallProtoWire.Pb().integer(1, 9).integer(1, 4).text(2, sessionCallId.toString()).data();
        assertThrows(IllegalArgumentException.class, () -> CallRelayCodec.control(repeated));
        assertThrows(IllegalArgumentException.class, () -> CallRelayCodec.control(control(9, null)));
        assertThrows(IllegalArgumentException.class, () -> CallRelayCodec.control(new byte[]{8, (byte) 128}));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.control(new CallProtoWire.Pb().integer(1, Long.MAX_VALUE).data()));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.control(
                        new CallProtoWire.Pb().integer(1, 38).text(2, sessionCallId.toString()).integer(40, 2).data()));
    }

    @Test
    public void repeatedContextReadsAndCompletedCallsCannotExhaustCallControlStorage() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of(sessionCall(CallRelayCodec.INCOMING))), 1);
        for (int i = 0; i < 1000; i++) {
            assertEquals(2, s.receive(control(28, null), "context-" + i, 2).messages().size());
        }
        assertNotNull(s.receive(control(9, sessionCallId), "reject", 3).control());
        s.update(new CallRelayCodec.Snapshot(true, List.of()), 4);
        assertNull(s.receive(control(9, sessionCallId), "reject", 5).control());
        for (int i = 0; i < 1000; i++) {
            UUID next = UUID.randomUUID();
            var c = new CallRelayCodec.Call(
                    next, CallRelayCodec.INCOMING, "Test", "5550100", "com.apple.coretelephony", "Android",
                    false, 1, 0, false, false, false);
            s.update(new CallRelayCodec.Snapshot(true, List.of(c)), 6);
            assertNotNull(s.receive(control(9, next), "new-call-control-" + i, 7).control());
        }
    }

    @Test
    public void callObservationsDoNotFillSideEffectLedgerOrEvictOutstandingOperations() {
        var tracker = new OperationalRequestTracker(3, ignored -> { });
        UUID epoch = tracker.newEpoch();
        var pending = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 60_000, "PING_WATCH");
        assertTrue(tracker.accept(pending, 1, () -> true));
        String command = CallRelayCodec.SNAPSHOT
                + Base64.getEncoder().encodeToString(new CallRelayCodec.Snapshot(true, List.of()).encode());
        for (int i = 0; i < 1000; i++) {
            var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 60_000, command);
            assertTrue(tracker.accept(request, 2, () -> true));
            tracker.callStateConsumed(request);
        }
        assertTrue(tracker.canSend(pending, 3));
    }

    // --- CallDial ---

    @Test
    public void onlyFreshNativePhoneNumbersCanBecomeDialRequests() {
        assertEquals(
                new CallRelayCodec.Dial(dialId, "5550100", dialNow, true, dialNativeId),
                CallRelayCodec.dial(dial(dialNow), dialNow));
        for (long sent : new long[]{dialNow - 30_001, dialNow + 5_001}) {
            assertThrows(IllegalArgumentException.class, () -> CallRelayCodec.dial(dial(sent), dialNow));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.dial(dial("5550100", "5550101", CallRelayCodec.TELEPHONY_PROVIDER, dialNow),
                        dialNow));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.dial(
                        dial("https://example.invalid", "https://example.invalid", CallRelayCodec.TELEPHONY_PROVIDER,
                                dialNow),
                        dialNow));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.dial(dial("*#06#", "*#06#", CallRelayCodec.TELEPHONY_PROVIDER, dialNow), dialNow));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.dial(
                        dial("*21*5550100#", "*21*5550100#", CallRelayCodec.TELEPHONY_PROVIDER, dialNow), dialNow));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallRelayCodec.dial(dial("5550100", "5550100", "example.voip", dialNow), dialNow));
        // watchOS 11+ control types up to 64 parse cleanly without throwing.
        byte[] watchOs11Control = new CallProtoWire.Pb().integer(1, 56).text(2, dialId.toString()).data();
        assertEquals(56, CallRelayCodec.control(watchOs11Control).type());
    }

    @Test
    public void unavailablePhoneRejectsWithoutProducingAndroidAction() {
        var s = new CallRelaySession();
        var result = s.receive(dial(dialNow), "dial", dialNow);
        assertNull(result.control());
        assertEquals(18, type(result.messages().get(0)));
        assertEquals(dialNativeId, CallProtoWire.Proto.parse(result.messages().get(0)).text(2, ""));
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow + 1);
        assertNull(s.receive(dial(dialNow), "late-retransmission", dialNow + 2).control());
    }

    @Test
    public void retransmittedDialCannotPlaceTwiceAndPendingHangupIsScoped() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        assertArrayEquals(dial(dialNow), s.receive(dial(dialNow), "first", dialNow).control());
        assertNull(s.receive(dial(dialNow), "different-message-id", dialNow + 1).control());
        assertArrayEquals(endDial(), s.receive(endDial(), "cancel", dialNow + 2).control());
        assertNull(s.receive(endDial(), "cancel", dialNow + 3).control());
    }

    @Test
    public void androidObservationConfirmsDialWithPhoneAudioEndpoint() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        s.receive(dial(dialNow), "dial", dialNow);
        var update = s.update(new CallRelayCodec.Snapshot(true, List.of(dialCall(3))), dialNow + 1);
        var p = CallProtoWire.Proto.parse(
                update.messages().stream().filter(m -> type(m) == 3).findFirst().orElseThrow());
        assertEquals(dialNativeId, p.text(2, ""));
        assertEquals(1, p.integer(24, -1));
        assertEquals(1, p.integer(25, -1));
        assertTrue(s.update(new CallRelayCodec.Snapshot(true, List.of(dialCall(1))), dialNow + 2)
                .messages()
                .stream()
                .anyMatch(m -> type(m) == 8));
    }

    @Test
    public void androidPlacementFailureReturnsNativeDialFailure() {
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        s.receive(dial(dialNow), "dial", dialNow);
        var failure = message(s.update(new CallRelayCodec.Snapshot(true, List.of(dialCall(6))), dialNow + 1), 18);
        assertEquals(dialNativeId, failure.text(2, ""));
        assertEquals(dialNativeId, CallProtoWire.Proto.parse(s.dialFailed(dialId, dialNow + 1)).text(2, ""));
    }

    @Test
    public void watchAudioDialKeepsItsIdentifierThroughAndroidCallUpdates() {
        var session = new CallRelaySession();
        session.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        assertArrayEquals(watchDial(), session.receive(watchDial(), "dial", dialNow, true).control());

        var dialing = new CallRelayCodec.Snapshot(true, List.of(dialCall(CallRelayCodec.DIALING)));
        var first = session.update(dialing, dialNow + 1);
        assertEquals(dialNativeId, message(first, 3).text(2, ""));
        var reported = CallProtoWire.Proto.parse(message(first, 26).bytes(14));
        assertEquals(dialNativeId, reported.text(1, ""));
        assertEquals(CallRelayCodec.DIALING, reported.integer(2, -1));
        assertEquals(1, reported.integer(12, -1));
        assertTrue(session.update(dialing, dialNow + 2).messages().isEmpty());

        byte[] readContext = new CallProtoWire.Pb().integer(1, 28).data();
        var reset = session.receive(readContext, "read-context", dialNow + 3);
        assertEquals(dialNativeId, CallProtoWire.Proto.parse(message(reset, 23).bytes(14)).text(1, ""));
        var active = session.update(
                new CallRelayCodec.Snapshot(true, List.of(dialCall(CallRelayCodec.ACTIVE))), dialNow + 4);
        assertEquals(dialNativeId, message(active, 8).text(2, ""));
        assertArrayEquals(endDial(), session.receive(endDial(), "end", dialNow + 5).control());
        var removed = session.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow + 6);
        assertEquals(dialNativeId, message(removed, 6).text(2, ""));
    }

    @Test
    public void watchAudioDialCannotPlaceBeforeMediaNegotiationExists() {
        var p = new CallProtoWire.Pb()
                .integer(1, 2)
                .text(2, dialId.toString())
                .text(3, "5550100")
                .bytes(33, new CallProtoWire.Pb().integer(1, 2).text(2, "5550100").data())
                .bytes(38, new CallProtoWire.Pb().text(1, CallRelayCodec.TELEPHONY_PROVIDER).data())
                .decimal(22, dialNow / 1000.0)
                .data();
        var s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        var result = s.receive(p, "watch-audio-dial", dialNow);
        assertNull(result.control());
        assertEquals(18, type(result.messages().get(0)));
    }

    @Test
    public void nativeWatchAudioDialStillRequiresAvailableIdlePhoneAndCannotReplay() {
        byte[] request = watchDial();
        var s = new CallRelaySession();
        assertNull(s.receive(request, "unavailable", dialNow, true).control());
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        assertNull(s.receive(request, "retransmitted-after-error", dialNow, true).control());
        s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of()), dialNow);
        assertArrayEquals(request, s.receive(request, "native-invitation", dialNow, true).control());
        assertNull(s.receive(request, "different-message-id", dialNow + 1, true).control());
        assertArrayEquals(endDial(), s.receive(endDial(), "pending-cancel", dialNow + 2).control());
        assertNull(s.receive(endDial(), "pending-cancel", dialNow + 3).control());
        s = new CallRelaySession();
        s.update(new CallRelayCodec.Snapshot(true, List.of(dialCall(CallRelayCodec.INCOMING))), dialNow);
        assertNull(s.receive(request, "busy", dialNow, true).control());
    }

    // --- CallRelayNativeSession ---

    @Test
    public void incomingUsesNativeSessionInvitationRatherThanOrdinaryData() {
        var sessions = new CallRelayNativeSession();
        byte[] incoming = incomingNativeCall();
        var frames = sessions.outgoing(incoming);
        assertEquals(1, frames.size());
        assertEquals(8, frames.get(0).command());
        var map = dictionary(frames.get(0));
        assertEquals(5L, map.get("v"));
        assertEquals(0L, map.get("t"));
        assertEquals(1L, map.get("ch"));
        assertEquals(true, map.get("cc"));
        assertEquals(true, map.get("pclm"));
        assertEquals(false, map.get("de"));
        assertArrayEquals(incoming, (byte[]) map.get("c"));
        assertEquals(0, ((byte[]) map.get("b")).length);
        assertNotEquals(map.get("s"), map.get("p"));
        assertTrue(sessions.outgoing(incoming).isEmpty());
    }

    @Test
    public void nativeRejectRoutesToOriginalAndroidCallOnlyOnce() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        var state = new CallRelaySession();
        state.update(
                new CallRelayCodec.Snapshot(
                        true,
                        List.of(new CallRelayCodec.Call(
                                nativeCall, 4, "Test", "5550100", CallRelayCodec.TELEPHONY_PROVIDER, "Android",
                                false, 1, 0, false, false, false))),
                2);
        byte[] reject = control(9, nativeCall);
        byte[] envelope = response(invite, nativePeer, reject);
        byte[] context = sessions.receive(10, envelope);
        assertArrayEquals(reject, context);
        assertArrayEquals(reject, state.receive(context, "native-reject", 3).control());
        assertNull(sessions.receive(10, envelope));
        assertNull(state.receive(context, "native-reject", 4).control());
    }

    @Test
    public void sessionCallAndParticipantMustAllMatchAndCannotSurviveReconnect() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        byte[] answer = control(4, nativeCall);
        assertNull(sessions.receive(9, response(invite, nativePeer, control(4, UUID.randomUUID()))));
        var foreign = new HashMap<Object, Object>(invite);
        foreign.put("s", UUID.randomUUID().toString());
        assertNull(sessions.receive(9, response(foreign, nativePeer, answer)));
        assertArrayEquals(answer, sessions.receive(9, response(invite, nativePeer, answer)));
        var foreignParticipant =
                (Map<?, ?>) AppleBinaryPropertyList.decode(response(invite, UUID.randomUUID(), control(9, nativeCall)));
        var data = new HashMap<Object, Object>(foreignParticipant);
        data.put("i", data.remove("c"));
        assertNull(sessions.receive(12, AppleBinaryPropertyList.encode(data)));
        assertNull(new CallRelayNativeSession().receive(9, response(invite, nativePeer, answer)));
    }

    @Test
    public void phoneHangupCancelsPendingInvitationAndKeepsOrdinaryStateMessage() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        var frames = sessions.outgoing(control(6, nativeCall));
        assertEquals(2, frames.size());
        assertEquals(0, frames.get(0).command());
        assertEquals(11, frames.get(1).command());
        var cancel = dictionary(frames.get(1));
        assertEquals(invite.get("s"), cancel.get("s"));
        assertEquals(invite.get("p"), cancel.get("p"));
        assertNull(sessions.receive(9, response(invite, nativePeer, control(4, nativeCall))));
    }

    @Test
    public void acceptedSessionCarriesEndAsSessionData() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        sessions.receive(9, response(invite, nativePeer, control(4, nativeCall)));
        var end = sessions.outgoing(control(6, nativeCall)).get(1);
        assertEquals(12, end.command());
        assertArrayEquals(control(6, nativeCall), (byte[]) dictionary(end).get("i"));
        assertFalse(dictionary(end).containsKey("c"));
    }

    @Test
    public void malformedEnvelopesCannotBecomeControls() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        assertThrows(IllegalArgumentException.class, () -> sessions.receive(9, new byte[512 * 1024 + 1]));
        assertThrows(
                IllegalArgumentException.class,
                () -> sessions.receive(
                        9,
                        AppleBinaryPropertyList.encode(Map.of(
                                "v", 5L, "s", "1-1-1-1-1", "p", nativePeer.toString(), "c", control(4, nativeCall)))));
        assertThrows(
                IllegalArgumentException.class,
                () -> sessions.receive(
                        9,
                        AppleBinaryPropertyList.encode(Map.of(
                                "v", 5L, "s", invite.get("s"), "p", nativePeer.toString(), "c",
                                new byte[]{8, (byte) 128}))));
    }

    @Test
    public void dialedStateDoesNotPretendMediaNegotiationAccepted() {
        var sessions = new CallRelayNativeSession();
        UUID session = UUID.randomUUID();
        byte[] dial = control(2, nativeCall);
        assertArrayEquals(
                dial,
                sessions.receive(
                        8,
                        AppleBinaryPropertyList.encode(
                                Map.of("v", 5L, "s", session.toString(), "p", nativePeer.toString(), "c", dial))));
        var frames = sessions.outgoing(control(3, nativeCall));
        assertEquals(1, frames.size());
        assertEquals(0, frames.get(0).command());
        assertEquals(10, sessions.outgoing(control(6, nativeCall)).get(1).command());
    }

    @Test
    public void androidPlacementFailureDeclinesWatchDialSession() {
        var sessions = new CallRelayNativeSession();
        var invite = Map.of("s", UUID.randomUUID().toString());
        sessions.receive(8, response(invite, nativePeer, control(2, nativeCall)));
        var frames = sessions.outgoing(CallRelayCodec.dialFailed(nativeCall.toString(), 1));
        assertEquals(10, frames.get(1).command());
        assertEquals(invite.get("s").toUpperCase(Locale.ROOT), dictionary(frames.get(1)).get("s"));
    }

    @Test
    public void nativeMediaAnswerWithoutCallUuidRemainsBoundToIncomingCallSession() {
        var sessions = new CallRelayNativeSession();
        sessions.prepareMedia(nativeCall, 0x10203040L);
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        byte[] offered = (byte[]) invite.get("c");
        assertEquals(0, CallProtoWire.Proto.parse(offered).integer(24, -1));
        assertTrue(CallMediaNegotiationCodec.fromRelay(offered).supportsOpus());
        UUID session = UUID.fromString((String) invite.get("s"));
        assertEquals(Set.of(session), sessions.mediaSessionIds());
        assertNull(sessions.receive(9, response(invite, nativePeer, CallMediaNegotiationCodec.answer(42, 1))));
        assertEquals(new CallRelayNativeSession.Media(nativeCall, session, 0x10203040L, 42), sessions.media().get(0));
        assertNull(sessions.receive(9, response(invite, UUID.randomUUID(), CallMediaNegotiationCodec.answer(43, 1))));
        assertEquals(42, sessions.media().get(0).remoteSsrc());
        sessions.outgoing(control(6, nativeCall));
        assertTrue(sessions.mediaSessionIds().isEmpty());
    }

    @Test
    public void pullAudioAcceptsWithTypeZeroOnlyForLivePreparedCall() {
        UUID session = UUID.randomUUID();
        var invitation = Map.of("s", session.toString());
        byte[] offer = new CallProtoWire.Pb()
                .integer(1, 31)
                .text(2, nativeCall.toString())
                .bytes(37, new CallProtoWire.Pb().bytes(2, CallMediaNegotiationCodec.opusBlob(42)).data())
                .data();
        var sessions = new CallRelayNativeSession();
        sessions.prepareMedia(nativeCall, 0x10203040L);
        assertNull(sessions.receive(8, response(invitation, nativePeer, offer)));
        assertTrue(sessions.drainMediaReplies().isEmpty());
        sessions.retainLiveCalls(Set.of(nativeCall));
        assertNull(sessions.receive(8, response(invitation, nativePeer, offer)));
        var reply = sessions.drainMediaReplies().get(0);
        assertEquals(9, reply.command());
        assertEquals(0, reply.nativeType());
        var dictionary = dictionary(reply);
        assertEquals(session.toString().toUpperCase(Locale.ROOT), dictionary.get("s"));
        assertPairedSessionAccept(dictionary);
        assertNull(CallProtoWire.Proto.parse((byte[]) dictionary.get("c")).bytes(2));
        assertEquals(new CallRelayNativeSession.Media(nativeCall, session, 0x10203040L, 42), sessions.media().get(0));
        assertTrue(sessions.watchRequestedAudio(nativeCall));
        assertNull(sessions.receive(11, response(invitation, nativePeer, new byte[0])));
        assertTrue(sessions.mediaSessionIds().isEmpty());
    }

    @Test
    public void watchAnswerCarriesNativeMediaOfferAlongsideAndroidAnswerControl() {
        var sessions = new CallRelayNativeSession();
        sessions.prepareMedia(nativeCall, 0x10203040L);
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        byte[] answer = new CallProtoWire.Pb()
                .integer(1, 4)
                .text(2, nativeCall.toString())
                .bytes(37, new CallProtoWire.Pb().bytes(2, CallMediaNegotiationCodec.opusBlob(42)).data())
                .data();
        assertArrayEquals(answer, sessions.receive(9, response(invite, nativePeer, answer)));
        assertEquals(
                new CallRelayNativeSession.Media(nativeCall, UUID.fromString((String) invite.get("s")), 0x10203040L, 42),
                sessions.media().get(0));
        assertEquals(12, sessions.outgoing(control(6, nativeCall)).get(1).command());
    }

    @Test
    public void subsequentSessionInfoCarriesHangupAndMuteControls() {
        var sessions = new CallRelayNativeSession();
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        sessions.receive(9, response(invite, nativePeer, control(4, nativeCall)));
        var state = new CallRelaySession();
        state.update(
                new CallRelayCodec.Snapshot(
                        true,
                        List.of(new CallRelayCodec.Call(
                                nativeCall, CallRelayCodec.ACTIVE, "Test", "5550100", CallRelayCodec.TELEPHONY_PROVIDER,
                                "Android", false, 1, 1, false, false, false))),
                2);
        var data = new HashMap<Object, Object>(
                (Map<?, ?>) AppleBinaryPropertyList.decode(response(invite, nativePeer, control(9, nativeCall))));
        data.put("i", data.remove("c"));
        byte[] end = sessions.receive(12, AppleBinaryPropertyList.encode(data));
        assertArrayEquals(control(9, nativeCall), end);
        assertArrayEquals(end, state.receive(end, "watch-end", 3).control());
        assertNull(state.receive(end, "watch-end", 4).control());
        data.put("c", end);
        assertThrows(IllegalArgumentException.class, () -> sessions.receive(12, AppleBinaryPropertyList.encode(data)));
    }

    @Test
    public void dialAndPullAudioRepliesAdvertiseLocalAudioUnitModel() throws Exception {
        byte[] offer = CallMediaCodecsAndTransportTest.syntheticOpusOffer();
        long localSsrc = 0x34df82b7L;
        long now = 1_800_000_000_000L;
        for (boolean dial : List.of(true, false)) {
            var sessions = new CallRelayNativeSession();
            var invitation = Map.of("s", UUID.randomUUID().toString());
            byte[] context = dial
                    ? mediaDial(now, offer)
                    : new CallProtoWire.Pb()
                            .integer(1, 31)
                            .text(2, nativeCall.toString())
                            .bytes(37, new CallProtoWire.Pb().bytes(2, offer).data())
                            .data();
            if (!dial) {
                sessions.prepareMedia(nativeCall, localSsrc);
                sessions.retainLiveCalls(Set.of(nativeCall));
            }
            sessions.receive(8, response(invitation, nativePeer, context));
            var reply = dial ? sessions.acceptDial(context, localSsrc, now) : sessions.drainMediaReplies().get(0);
            var body = CallProtoWire.Proto.parse((byte[]) dictionary(reply).get("c"));
            byte[] compressed = CallProtoWire.Proto.parse(body.bytes(37)).bytes(2);
            try (var input = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
                var audio = CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(input.readAllBytes()).bytes(3));
                assertEquals(
                        "Native callee advertises its local audio-unit model independently of the caller",
                        0,
                        audio.integer(2, -1));
                assertEquals(localSsrc, audio.integer(1, -1));
                assertEquals(64, audio.integer(4, -1));
            }
        }
    }

    @Test
    public void watchDialAcceptsNativeTypeZeroBeforeAndroidDialedAndUsesWatchEndpoint() {
        long now = 1_800_000_000_000L;
        UUID session = UUID.randomUUID();
        var sessions = new CallRelayNativeSession();
        byte[] dial = mediaDial(now, true);
        var invitation = Map.of("s", session.toString());
        assertArrayEquals(dial, sessions.receive(8, response(invitation, nativePeer, dial)));
        assertThrows(IllegalArgumentException.class, () -> new CallRelayNativeSession().acceptDial(dial, 1, now));
        var answer = sessions.acceptDial(dial, 0x10203040L, now);
        assertEquals(9, answer.command());
        assertEquals(0, answer.nativeType());
        var accepted = dictionary(answer);
        assertEquals(session.toString().toUpperCase(Locale.ROOT), accepted.get("s"));
        assertPairedSessionAccept(accepted);
        var body = CallProtoWire.Proto.parse((byte[]) accepted.get("c"));
        assertEquals(0, body.integer(1, -1));
        assertNull(body.bytes(2));
        assertEquals(0x10203040L, CallMediaNegotiationCodec.fromRelay((byte[]) accepted.get("c")).ssrc());
        assertEquals(new CallRelayNativeSession.Media(nativeCall, session, 0x10203040L, 42), sessions.media().get(0));
        assertTrue(sessions.watchRequestedAudio(nativeCall));
        assertThrows(IllegalArgumentException.class, () -> sessions.acceptDial(dial, 2, now));
        var observed = new CallRelayCodec.Call(
                nativeCall, 3, "", "5550100", CallRelayCodec.TELEPHONY_PROVIDER, "Android",
                true, now, 0, false, true, false);
        var frames = sessions.outgoing(CallRelayCodec.dialed(observed, nativeCall.toString(), now));
        assertEquals(1, frames.size());
        assertEquals(0, frames.get(0).command());
        var state = CallProtoWire.Proto.parse(frames.get(0).payload());
        assertEquals(3, state.integer(1, -1));
        assertEquals(0, state.integer(24, -1));
        assertEquals(0, state.integer(25, -1));
        assertEquals(nativeCall.toString(), state.text(2, ""));
        var end = sessions.outgoing(control(6, nativeCall));
        assertEquals(12, end.get(1).command());
        assertTrue(sessions.mediaSessionIds().isEmpty());
    }

    @Test
    public void invalidOrStaleWatchDialCannotAcceptMedia() {
        long now = 1_800_000_000_000L;
        var sessions = new CallRelayNativeSession();
        var invitation = Map.of("s", UUID.randomUUID().toString());
        byte[] missing = mediaDial(now, false);
        sessions.receive(8, response(invitation, nativePeer, missing));
        assertThrows(IllegalArgumentException.class, () -> sessions.acceptDial(missing, 1, now));
        assertTrue(sessions.mediaSessionIds().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> sessions.acceptDial(mediaDial(now, true), 1, now + 30_001));
        assertTrue(sessions.mediaSessionIds().isEmpty());
    }

    @Test
    public void acceptedWatchDialCancellationRemainsParticipantAndSessionScoped() {
        long now = 1_800_000_000_000L;
        var sessions = new CallRelayNativeSession();
        var invitation = Map.of("s", UUID.randomUUID().toString());
        byte[] dial = mediaDial(now, true);
        sessions.receive(8, response(invitation, nativePeer, dial));
        sessions.acceptDial(dial, 1, now);
        byte[] end = control(9, nativeCall);
        assertNull(sessions.receive(
                12,
                AppleBinaryPropertyList.encode(
                        Map.of("v", 5L, "s", invitation.get("s"), "p", UUID.randomUUID().toString(), "i", end))));
        assertArrayEquals(
                end,
                sessions.receive(
                        12,
                        AppleBinaryPropertyList.encode(
                                Map.of("v", 5L, "s", invitation.get("s"), "p", nativePeer.toString(), "i", end))));
    }

    @Test
    public void mediaReadinessAloneCannotTakePhoneOrHeadphoneAudio() {
        var sessions = new CallRelayNativeSession();
        sessions.prepareMedia(nativeCall, 1);
        var invite = dictionary(sessions.outgoing(incomingNativeCall()).get(0));
        sessions.receive(9, response(invite, nativePeer, CallMediaNegotiationCodec.answer(42, 1)));
        assertEquals(1, sessions.media().size());
        assertFalse(sessions.watchRequestedAudio(nativeCall));
        sessions.receive(9, response(invite, nativePeer, control(4, nativeCall)));
        assertTrue(sessions.watchRequestedAudio(nativeCall));
        sessions.outgoing(control(6, nativeCall));
        assertFalse(sessions.watchRequestedAudio(nativeCall));
    }
}
