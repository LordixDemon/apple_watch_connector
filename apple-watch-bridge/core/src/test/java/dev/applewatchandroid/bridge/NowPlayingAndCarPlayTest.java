package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public class NowPlayingAndCarPlayTest {
    private static final UUID PHONE = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID EPOCH = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final String SESSION = "30000000-0000-0000-0000-000000000003";

    private static NowPlayingCodec.State state() {
        return new NowPlayingCodec.State(
                "40000000-0000-0000-0000-000000000004",
                "test.player",
                "Test player",
                "Fixture title",
                "Fixture artist",
                "Fixture album",
                180000,
                12000,
                1,
                700000000,
                List.of(1L, 2L, 3L, 5L, 6L, 45L, 46L, 47L, 1000L),
                3,
                1,
                .5,
                new byte[]{(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9});
    }

    private static NowPlayingCodec.State state(int track, long position, double rate, int image) {
        return new NowPlayingCodec.State(
                "40000000-0000-0000-0000-000000000004",
                "test.player",
                "Test player",
                "Fixture track " + track,
                "Fixture artist",
                "Fixture album",
                180000,
                position,
                rate,
                700000000 + position / 1000.0,
                List.of(1L, 2L, 3L, 5L, 6L),
                0,
                0,
                .5,
                image < 0 ? new byte[0] : new byte[]{(byte) image});
    }

    private static NowPlayingCodec.State playback(String title, long position, double rate, double timestamp) {
        var s = state();
        return new NowPlayingCodec.State(
                s.playerId(),
                s.bundle(),
                s.appName(),
                title,
                s.artist(),
                s.album(),
                s.durationMs(),
                position,
                rate,
                timestamp,
                s.commands(),
                s.repeat(),
                s.shuffle(),
                s.volume(),
                s.artwork());
    }

    private static byte[] envelope(String type, byte[] data) {
        var map = new LinkedHashMap<String, Object>();
        map.put("messageid", 17L);
        map.put("type", type);
        if (type.equals("RemoteControl") || type.equals("ConnectRemoteControl")) {
            map.put("destination", PHONE.toString().toUpperCase(Locale.ROOT));
            map.put("session", SESSION);
        }
        if (data != null) {
            map.put("data", data);
        }
        return AppleBinaryPropertyList.encode(map);
    }

    private static NowPlayingCodec.Proto protocol(byte[] dictionary) {
        byte[] bytes = (byte[]) NowPlayingCodec.dictionary(dictionary).get("data");
        ByteBuffer b = ByteBuffer.wrap(bytes);
        int length = (int) NowPlayingCodec.varint(b);
        assertEquals(length, b.remaining());
        byte[] p = new byte[length];
        b.get(p);
        return NowPlayingCodec.Proto.parse(p);
    }

    private static NowPlayingSession connected() {
        var s = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3);
        s.start();
        s.update(state());
        s.receive(envelope("ConnectRemoteControl", null), 100);
        return s;
    }

    // --- NowPlayingSession ---

    @Test
    public void nativeDiscoveryFrameProducesIdsOutputDeviceDescriptor() {
        // 21S71 MRSetDiscoveryModeMessage type101, envelope field82, mode field1.
        byte[] nativeFrame = {7, 8, 101, (byte) 0x92, 5, 2, 8, 2};
        var out = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3)
                .receive(envelope("Discovery", nativeFrame), 100);
        assertEquals(List.of(101), out.receivedTypes());
        assertEquals(1, out.dictionaries().size());
        var p = protocol(out.dictionaries().get(0));
        assertEquals(109, p.integer(1, 0));
        var descriptor = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(p.bytes(91)).bytes(1));
        assertEquals(3, descriptor.integer(57, 0));
        assertEquals(1, descriptor.integer(50, 0));
        assertEquals(1, descriptor.integer(7, 0));
        assertEquals(1, descriptor.integer(28, 0));
        assertEquals(1, descriptor.integer(56, 0));
        assertEquals(PHONE.toString().toUpperCase(Locale.ROOT), descriptor.text(43, ""));
        assertNotEquals(descriptor.text(43, ""), descriptor.text(3, ""));
        assertEquals(
                NowPlayingCodec.Proto.parse(NowPlayingCodec.deviceInfo(
                                CompanionProtocolProfile.IOS_LEGACY_S3, PHONE.toString().toUpperCase(Locale.ROOT)))
                        .text(26, ""),
                descriptor.text(3, ""));
    }

    @Test
    public void nativeDiscoveryConfigurationIsPreserved() {
        byte[] config = new NowPlayingCodec.Pb().integer(1, 8).text(2, "fixture-context").integer(4, 1).data();
        byte[] request = new NowPlayingCodec.Pb().integer(1, 2).bytes(3, config).data();
        var out = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3)
                .receive(
                        envelope("Discovery", NowPlayingCodec.frame(NowPlayingCodec.protocol(101, 82, request, "discover"))),
                        100);
        assertArrayEquals(config, NowPlayingCodec.Proto.parse(protocol(out.dictionaries().get(0)).bytes(91)).bytes(2));
    }

    @Test
    public void subscriptionUpdatesReachStateHandlersBeforeSeparateCompletion() {
        byte[] config = new NowPlayingCodec.Pb().integer(1, 1).integer(2, 1).integer(3, 1).integer(6, 1).data();
        var out = connected()
                .receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(16, 21, config, "subscribe"))),
                        100);
        var messages = out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).toList();
        // 21S71 sendMessage:timeout:reply: appends a generic reply to MRCompositeMessage's children.
        assertEquals(0, messages.get(messages.size() - 1).integer(1, -1));
        assertEquals("subscribe", messages.get(messages.size() - 1).text(2, ""));
        assertTrue(messages.stream().anyMatch(m -> m.integer(1, 0) == 4));
        for (var update : messages.subList(0, messages.size() - 1)) {
            if (update.integer(1, 0) != 77) {
                assertNull(update.bytes(2)); // Endpoint selection is its own request.
            }
        }
        assertEquals(messages.size(), messages.stream().map(m -> m.text(85, "")).distinct().count());
        assertTrue(messages.stream().allMatch(m -> !m.text(85, "").isEmpty()));
    }

    @Test
    public void phoneInfoAdvertisesOneLocalDeviceAndSeparateMessageIdentity() {
        var info = NowPlayingCodec.Proto.parse(
                NowPlayingCodec.deviceInfo(CompanionProtocolProfile.IOS_LEGACY_S3, PHONE.toString()));
        assertEquals(1, info.integer(21, 0));
        assertEquals(1, info.integer(22, 0));
        var message = NowPlayingCodec.Proto.parse(NowPlayingCodec.protocol(
                15,
                20,
                NowPlayingCodec.deviceInfo(CompanionProtocolProfile.IOS_LEGACY_S3, PHONE.toString()),
                "request"));
        assertEquals("request", message.text(2, ""));
        assertNotEquals("request", message.text(85, ""));
        UUID.fromString(message.text(85, ""));
    }

    @Test
    public void watchSubscriptionReceivesConnectedOutputDevicesBeforePlayerState() {
        // Observed 21S71 subscription flags=21: now-playing, volume, output devices; no reply requested.
        byte[] config = new NowPlayingCodec.Pb().integer(1, 1).integer(3, 1).integer(5, 1).data();
        var out = connected()
                .receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(16, 21, config, null))),
                        100);
        var first = protocol(out.dictionaries().get(0));
        assertEquals(65, first.integer(1, 0));
        var sync = NowPlayingCodec.Proto.parse(first.bytes(69));
        byte[] discovered = NowPlayingCodec.Proto.parse(
                        NowPlayingCodec.outputDevices(CompanionProtocolProfile.IOS_LEGACY_S3, PHONE.toString(), null))
                .bytes(1);
        assertArrayEquals(discovered, sync.bytes(1));
        assertArrayEquals(discovered, sync.bytes(3));
        assertTrue(out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).anyMatch(m -> m.integer(1, 0) == 4));
        assertTrue(out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).allMatch(m -> m.bytes(2) == null));
        byte[] withoutOutputs = new NowPlayingCodec.Pb().integer(1, 1).data();
        var next = connected()
                .receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(16, 21, withoutOutputs, null))),
                        100);
        assertTrue(next.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).noneMatch(m -> m.integer(1, 0) == 65));
    }

    @Test
    public void connectUsesDictionaryReplyIdAndKeepsProtobufOutOfReply() {
        var out = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3)
                .receive(envelope("ConnectRemoteControl", null), 100);
        var reply = NowPlayingCodec.dictionary(out.dictionaries().get(0));
        assertEquals(17L, reply.get("replyid"));
        assertFalse(reply.containsKey("data"));
        assertFalse(reply.containsKey("type"));
        assertFalse(reply.containsKey("destination"));
    }

    @Test
    public void nativeIdsReplyDoesNotRequireTypeOrRoutingFields() {
        byte[] reply = AppleBinaryPropertyList.encode(Map.of("messageid", 19L, "replyid", 17L));
        var out = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3).receive(reply, 100);
        assertTrue(out.dictionaries().isEmpty());
        assertTrue(out.controls().isEmpty());
    }

    @Test
    public void nativeOpaqueSessionTokenConnectsAndCarriesControlData() {
        var session = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3);
        String opaque = "MediaRemote-session-fixture_1";
        byte[] connect = AppleBinaryPropertyList.encode(Map.of(
                "messageid", 17L,
                "type", "ConnectRemoteControl",
                "destination", PHONE.toString().toUpperCase(Locale.ROOT),
                "session", opaque));
        assertEquals(1, session.receive(connect, 100).dictionaries().size());
        byte[] request = AppleBinaryPropertyList.encode(Map.of(
                "messageid", 18L,
                "type", "RemoteControl",
                "destination", PHONE.toString().toUpperCase(Locale.ROOT),
                "session", opaque,
                "data", NowPlayingCodec.frame(NowPlayingCodec.protocol(49, 53, new byte[0], "volume"))));
        assertEquals(List.of(49), session.receive(request, 100).receivedTypes());
    }

    @Test
    public void activeClientUsesNativeAlwaysVisiblePolicyConsistently() {
        var client = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(NowPlayingCodec.setClient(state())).bytes(1));
        var pathClient =
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(NowPlayingCodec.playerPath(state())).bytes(2));
        // 21S71 MRMediaRemoteCopyNowPlayingVisibilityDescription: 1 = AlwaysVisible.
        assertEquals(1, client.integer(5, 0));
        assertEquals(1, pathClient.integer(5, 0));
        assertEquals(
                0,
                NowPlayingCodec.Proto.parse(
                                NowPlayingCodec.Proto.parse(NowPlayingCodec.setClient(NowPlayingCodec.State.empty()))
                                        .bytes(1))
                        .integer(5, -1));
    }

    @Test
    public void publishedClientAndTrackHaveStablePositiveProcessIdentity() {
        var s = state();
        var client = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(NowPlayingCodec.setClient(s)).bytes(1));
        var path = NowPlayingCodec.Proto.parse(NowPlayingCodec.playerPath(s));
        long pid = client.integer(1, 0);
        assertTrue(pid > 0);
        assertTrue(pid <= Integer.MAX_VALUE);
        assertEquals(pid, NowPlayingCodec.Proto.parse(path.bytes(2)).integer(1, 0));
        assertEquals(pid, playback("New fixture track", 0, 1, 700000001).processIdentifier());
        assertEquals(0, NowPlayingCodec.State.empty().processIdentifier());
        var message = NowPlayingCodec.Proto.parse(NowPlayingCodec.setState(s, null, false));
        assertEquals(pid, NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(message.bytes(9)).bytes(2)).integer(1, 0));
    }

    @Test
    public void stateContainsNativeTimelinePlayerPathAndArtwork() {
        var out = connected()
                .receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(3, 8, new byte[0], "get"))),
                        100);
        var p = out.dictionaries().stream()
                .map(NowPlayingAndCarPlayTest::protocol)
                .filter(v -> v.integer(1, 0) == 4)
                .findFirst()
                .orElseThrow();
        assertEquals("get", p.text(2, ""));
        var set = NowPlayingCodec.Proto.parse(p.bytes(9));
        var info = NowPlayingCodec.Proto.parse(set.bytes(1));
        assertEquals(180, info.decimal(3, 0), 0);
        assertEquals(12, info.decimal(4, 0), 0);
        assertEquals(1, info.decimal(5, 0), 0);
        assertEquals(700000000, info.decimal(8, 0), 0);
        assertEquals("Fixture title", info.text(9, ""));
        var queue = NowPlayingCodec.Proto.parse(set.bytes(3));
        var item = NowPlayingCodec.Proto.parse(queue.bytes(2));
        assertArrayEquals(state().artwork(), item.bytes(3));
        assertEquals(1, set.integer(6, 0));
        assertNotNull(set.bytes(9));
        assertTrue(out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).noneMatch(v -> v.integer(1, 0) == 56));
    }

    @Test
    public void splitAndCoalescedFramesPreserveMessages() {
        var s = connected();
        byte[] frame = NowPlayingCodec.frame(NowPlayingCodec.protocol(49, 53, new byte[0], "v"));
        assertTrue(s.receive(envelope("RemoteControl", Arrays.copyOf(frame, 3)), 100).dictionaries().isEmpty());
        byte[] rest = BridgeTestBytes.concat(Arrays.copyOfRange(frame, 3, frame.length), frame);
        assertEquals(List.of(49, 49), s.receive(envelope("RemoteControl", rest), 100).receivedTypes());
    }

    @Test
    public void commandAcknowledgementWaitsForAndroidAndRejectsStaleEpoch() {
        var s = connected();
        byte[] pause = NowPlayingCodec.protocol(1, 6, new NowPlayingCodec.Pb().integer(1, 2).data(), "pause");
        var out = s.receive(envelope("RemoteControl", NowPlayingCodec.frame(pause)), 100);
        assertTrue(out.dictionaries().isEmpty());
        assertEquals(1, out.controls().size());
        var control = NowPlayingCodec.dictionary(out.controls().get(0));
        assertEquals(state().playerId(), control.get("player"));
        assertEquals(2L, control.get("command"));
        byte[] wrong = AppleBinaryPropertyList.encode(Map.of(
                "epoch", UUID.randomUUID().toString(),
                "request", control.get("request"),
                "success", true,
                "volume", false));
        assertThrows(IllegalArgumentException.class, () -> s.result(wrong, 200));
        byte[] result = AppleBinaryPropertyList.encode(Map.of(
                "epoch", EPOCH.toString(),
                "request", control.get("request"),
                "success", true,
                "volume", false));
        var answer = s.result(result, 200);
        assertEquals("pause", protocol(answer.dictionaries().get(0)).text(2, ""));
        assertTrue(s.result(result, 201).dictionaries().isEmpty());
    }

    @Test
    public void disconnectedSessionAndUnsupportedCommandCannotControlAndroid() {
        byte[] stop = NowPlayingCodec.frame(
                NowPlayingCodec.protocol(1, 6, new NowPlayingCodec.Pb().integer(1, 4).data(), "stop"));
        var stale = new NowPlayingSession(PHONE, EPOCH, CompanionProtocolProfile.IOS_LEGACY_S3)
                .receive(envelope("RemoteControl", stop), 100);
        assertTrue(stale.controls().isEmpty());
        assertTrue(stale.dictionaries().isEmpty());
        var out = connected().receive(envelope("RemoteControl", stop), 100);
        assertTrue(out.controls().isEmpty());
        assertEquals(1, out.dictionaries().size());
    }

    @Test
    public void snapshotRoundtripAndPolicyRejectCorruptData() {
        var decoded = NowPlayingCodec.State.decode(state().encode());
        assertEquals(state().title(), decoded.title());
        assertArrayEquals(state().artwork(), decoded.artwork());
        String command = NowPlayingCodec.SNAPSHOT + Base64.getEncoder().encodeToString(state().encode());
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        assertFalse(OperationalCommandPolicy.isAllowed(NowPlayingCodec.SNAPSHOT + "bm90IGEgcGxpc3Q="));
        assertThrows(
                IllegalArgumentException.class,
                () -> NowPlayingCodec.Proto.parse(new byte[]{10, (byte) 255, (byte) 255, (byte) 255, 127}));
        assertThrows(
                IllegalArgumentException.class,
                () -> connected().receive(envelope("RemoteControl", new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128}),
                        100));
    }

    @Test
    public void playbackQueueRequestIdUsesNativeField11() {
        byte[] request = new NowPlayingCodec.Pb().text(11, "queue-fixture").integer(3, 1).data();
        var set = NowPlayingCodec.Proto.parse(NowPlayingCodec.setState(state(), request));
        assertEquals("queue-fixture", NowPlayingCodec.Proto.parse(set.bytes(3)).text(4, ""));
        assertArrayEquals(request, set.bytes(10));
    }

    @Test
    public void explicitArtworkFetchReceivesImageInItsCorrelatedQueueResponse() {
        byte[] request = new NowPlayingCodec.Pb().text(11, "artwork-query").integer(3, 1).data();
        var out = connected()
                .receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(32, 37, request, "fetch"))),
                        100);
        var messages = out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).toList();
        var reply = messages.stream().filter(p -> p.integer(1, 0) == 4).findFirst().orElseThrow();
        assertEquals("fetch", reply.text(2, ""));
        var state = NowPlayingCodec.Proto.parse(reply.bytes(9));
        assertArrayEquals(request, state.bytes(10));
        var queue = NowPlayingCodec.Proto.parse(state.bytes(3));
        assertEquals("artwork-query", queue.text(4, ""));
        assertArrayEquals(state().artwork(), NowPlayingCodec.Proto.parse(queue.bytes(2)).bytes(3));
        assertTrue(messages.stream().noneMatch(p -> p.integer(1, 0) == 56)); // No duplicate asynchronous image.
    }

    @Test
    public void mediaRouteUsesUrgentClassC() {
        var route = IdsApplicationRoute.forTopic(NowPlayingCodec.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, route.idsProtectionClass);
        assertEquals(300, route.idsPriority);
    }

    @Test
    public void reconnectBurstRetainsInitializedPlayerAndAcceptsNewSessions() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                100);
        for (int i = 0; i < 40; i++) {
            byte[] connect = AppleBinaryPropertyList.encode(Map.of(
                    "messageid", 100L + i,
                    "type", "ConnectRemoteControl",
                    "destination", PHONE.toString().toUpperCase(Locale.ROOT),
                    "session", "reconnect-" + i));
            assertEquals(1, s.receive(connect, 101 + i).dictionaries().size());
        }
        var update = s.update(playback(state().title(), 45000, 1, 700000001));
        assertFalse(update.dictionaries().isEmpty());
        assertTrue(update.dictionaries().stream().allMatch(d -> SESSION.equals(NowPlayingCodec.dictionary(d).get("session"))));
        byte[] pause = NowPlayingCodec.frame(
                NowPlayingCodec.protocol(1, 6, new NowPlayingCodec.Pb().integer(1, 2).data(), "pause"));
        var out = s.receive(envelope("RemoteControl", pause), 200);
        assertEquals(1, out.controls().size());
        var pending = NowPlayingCodec.dictionary(out.controls().get(0));
        byte[] stale = AppleBinaryPropertyList.encode(Map.of(
                "messageid", 200L,
                "type", "RemoteControl",
                "destination", PHONE.toString().toUpperCase(Locale.ROOT),
                "session", "obsolete-session",
                "data", pause));
        assertTrue(s.receive(stale, 201).controls().isEmpty());
        byte[] result = AppleBinaryPropertyList.encode(Map.of(
                "epoch", EPOCH.toString(),
                "request", pending.get("request"),
                "success", true,
                "volume", false));
        assertEquals("pause", protocol(s.result(result, 202).dictionaries().get(0)).text(2, ""));
    }

    @Test
    public void duplicateConnectPreservesPartiallyReceivedFrame() {
        var s = connected();
        byte[] frame = NowPlayingCodec.frame(NowPlayingCodec.protocol(49, 53, new byte[0], "volume"));
        assertTrue(s.receive(envelope("RemoteControl", Arrays.copyOf(frame, 3)), 100).dictionaries().isEmpty());
        s.receive(envelope("ConnectRemoteControl", null), 101);
        var out = s.receive(envelope("RemoteControl", Arrays.copyOfRange(frame, 3, frame.length)), 102);
        assertEquals(List.of(49), out.receivedTypes());
        assertEquals("volume", protocol(out.dictionaries().get(0)).text(2, ""));
    }

    @Test
    public void systemEndpointSubscriptionSelectsPairedPhoneAndConsumesItsCompletion() {
        var s = connected();
        byte[] config = new NowPlayingCodec.Pb().integer(1, 1).integer(3, 1).integer(5, 1).integer(6, 1).data();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var out = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(16, 21, config, null))), 100);
        var selected = out.dictionaries().stream()
                .map(NowPlayingAndCarPlayTest::protocol)
                .filter(m -> m.integer(1, 0) == 77)
                .findFirst()
                .orElseThrow();
        var request = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(selected.bytes(81)).bytes(1));
        assertEquals(PHONE.toString().toUpperCase(Locale.ROOT), request.text(1, ""));
        assertEquals(0, request.integer(5, -1));
        assertEquals(0, request.integer(2, -1));
        var reply = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(0, 0, null, selected.text(2, "")))),
                101);
        assertTrue(reply.dictionaries().isEmpty());
        assertTrue(s.describeLastMessage().contains("endpointApplied=true"));
        var update = s.update(state());
        assertTrue(update.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).noneMatch(m -> m.integer(1, 0) == 77));
        s.update(NowPlayingCodec.State.empty());
        assertTrue(s.update(state()).dictionaries().stream()
                .map(NowPlayingAndCarPlayTest::protocol)
                .anyMatch(m -> m.integer(1, 0) == 77));
    }

    @Test
    public void failedEndpointSelectionAndUnsolicitedCompletionCannotLoopReplies() {
        var s = connected();
        byte[] config = new NowPlayingCodec.Pb().integer(6, 1).data();
        var out = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(16, 21, config, null))), 100);
        var selected = out.dictionaries().stream()
                .map(NowPlayingAndCarPlayTest::protocol)
                .filter(m -> m.integer(1, 0) == 77)
                .findFirst()
                .orElseThrow();
        byte[] error = new NowPlayingCodec.Pb().integer(1, 0).text(2, selected.text(2, "")).integer(4, 6).data();
        assertTrue(s.receive(envelope("RemoteControl", NowPlayingCodec.frame(error)), 101).dictionaries().isEmpty());
        assertTrue(s.describeLastMessage().contains("endpointApplied=false"));
        assertTrue(s.receive(
                        envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(0, 0, null, "old-reply"))),
                        102)
                .dictionaries()
                .isEmpty());
    }

    @Test
    public void commandDiagnosticsContainReasonWithoutMediaOrClientIdentity() {
        var s = connected();
        byte[] client = new NowPlayingCodec.Pb().text(2, "other.fixture.player").data();
        byte[] path = new NowPlayingCodec.Pb().bytes(2, client).data();
        byte[] request = new NowPlayingCodec.Pb().integer(1, 2).bytes(3, path).data();
        var out = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(1, 6, request, "pause"))), 100);
        assertTrue(out.controls().isEmpty());
        assertTrue(s.describeLastMessage().contains("command=2"));
        assertTrue(s.describeLastMessage().contains("rejected=target-player"));
        assertFalse(s.describeLastMessage().contains("other.fixture.player"));
        assertFalse(s.describeLastMessage().contains(state().title()));
    }

    @Test
    public void commandReplyWrapsNativeResultAndKeepsCommandIdSeparateFromReplyId() {
        var s = connected();
        byte[] options = new NowPlayingCodec.Pb().text(32, "command-fixture").data();
        byte[] request = new NowPlayingCodec.Pb().integer(1, 2).bytes(2, options).data();
        var out = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(1, 6, request, "reply-fixture"))),
                100);
        var control = NowPlayingCodec.dictionary(out.controls().get(0));
        byte[] result = AppleBinaryPropertyList.encode(Map.of(
                "epoch", EPOCH.toString(),
                "request", control.get("request"),
                "success", true,
                "volume", false));
        var p = protocol(s.result(result, 101).dictionaries().get(0));
        assertEquals("reply-fixture", p.text(2, ""));
        var outer = NowPlayingCodec.Proto.parse(p.bytes(7));
        assertEquals(0, outer.integer(1, -1));
        assertEquals("command-fixture", outer.text(4, ""));
        assertEquals(0, outer.integer(2, -1));
        var inner = NowPlayingCodec.Proto.parse(outer.bytes(6));
        assertEquals(0, inner.integer(2, -1));
        var status = NowPlayingCodec.Proto.parse(inner.bytes(3));
        assertEquals(0, status.integer(1, -1));
        assertEquals(3, status.integer(2, -1));
        assertNotNull(inner.bytes(1));
        assertNull(outer.bytes(3));
    }

    @Test
    public void switchingAndroidSourceRemovesPreviousWatchClientBeforePublishingNewState() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var old = state();
        var next = new NowPlayingCodec.State(
                "50000000-0000-0000-0000-000000000005",
                "other.fixture.player",
                "Other player",
                "Other title",
                "Other artist",
                "",
                200000,
                1000,
                1,
                700000001,
                List.of(1L, 2L),
                0,
                0,
                -1,
                new byte[0]);
        var out = s.update(next);
        var first = protocol(out.dictionaries().get(0));
        assertEquals(53, first.integer(1, 0));
        assertEquals(old.bundle(), NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(first.bytes(57)).bytes(1)).text(2, ""));
        var client = protocol(out.dictionaries().get(1));
        assertEquals(46, client.integer(1, 0));
        assertEquals(next.bundle(), NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(client.bytes(50)).bytes(1)).text(2, ""));
        assertTrue(s.update(next).dictionaries().stream()
                .map(NowPlayingAndCarPlayTest::protocol)
                .noneMatch(m -> m.integer(1, 0) == 53));
    }

    @Test
    public void replacingMediaSessionWithinOneAppRemovesOldProcessIdentity() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var old = state();
        var next = new NowPlayingCodec.State(
                "50000000-0000-0000-0000-000000000005",
                old.bundle(),
                old.appName(),
                old.title(),
                old.artist(),
                old.album(),
                old.durationMs(),
                old.positionMs(),
                old.rate(),
                old.timestamp(),
                old.commands(),
                old.repeat(),
                old.shuffle(),
                old.volume(),
                old.artwork());
        assertNotEquals(old.processIdentifier(), next.processIdentifier());
        var out = s.update(next);
        var first = protocol(out.dictionaries().get(0));
        assertEquals(53, first.integer(1, 0));
        assertEquals(
                old.processIdentifier(),
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(first.bytes(57)).bytes(1)).integer(1, 0));
        var client = protocol(out.dictionaries().get(1));
        assertEquals(46, client.integer(1, 0));
        assertEquals(
                next.processIdentifier(),
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(client.bytes(50)).bytes(1)).integer(1, 0));
    }

    @Test
    public void progressCallbacksDoNotQueueRepeatedArtworkOrState() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        for (int second = 1; second <= 60; second++) {
            assertTrue(s.update(playback(state().title(), 12000 + 1000L * second, 1, 700000000 + second))
                    .dictionaries()
                    .isEmpty());
        }
        assertTrue(NowPlayingCodec.samePlayback(state(), playback(state().title(), 13000, 1, 700000001)));
    }

    @Test
    public void pauseAndSeekUpdateImmediatelyWithoutRepeatingArtworkOrIdentity() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var pause = s.update(playback(state().title(), 13000, 0, 700000001));
        assertEquals(1, pause.dictionaries().size());
        var p = protocol(pause.dictionaries().get(0));
        assertEquals(4, p.integer(1, 0));
        var set = NowPlayingCodec.Proto.parse(p.bytes(9));
        assertEquals(2, set.integer(6, 0));
        var item = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(set.bytes(3)).bytes(2));
        assertNull(item.bytes(3));
        assertEquals(1, NowPlayingCodec.Proto.parse(item.bytes(2)).integer(19, 0));
        var seek = s.update(playback(state().title(), 42000, 0, 700000002));
        assertEquals(1, seek.dictionaries().size());
        var info = NowPlayingCodec.Proto.parse(
                NowPlayingCodec.Proto.parse(protocol(seek.dictionaries().get(0)).bytes(9)).bytes(1));
        assertEquals(42, info.decimal(4, 0), 0);
    }

    @Test
    public void newTrackIncludesArtworkEvenWhenImageBytesAreUnchanged() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var out = s.update(playback("Second fixture track", 0, 1, 700000001));
        var messages = out.dictionaries().stream().map(NowPlayingAndCarPlayTest::protocol).toList();
        assertEquals(List.of(4L), messages.stream().map(m -> m.integer(1, 0)).toList());
        var item = NowPlayingCodec.Proto.parse(
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(messages.get(0).bytes(9)).bytes(3)).bytes(2));
        assertArrayEquals(state().artwork(), item.bytes(3));
        assertEquals("Second fixture track", NowPlayingCodec.Proto.parse(item.bytes(2)).text(1, ""));
    }

    @Test
    public void artworkArrivingAfterTrackMetadataUpdatesTheQueueWithoutAWatchRequest() {
        var s = connected();
        s.receive(envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                99);
        var old = state();
        var text = new NowPlayingCodec.State(
                old.playerId(), old.bundle(), old.appName(), "Later artwork", old.artist(), old.album(),
                old.durationMs(), 0, 1, 700000001, old.commands(), old.repeat(), old.shuffle(), old.volume(),
                new byte[0]);
        var withoutImage = protocol(s.update(text).dictionaries().get(0));
        var oldItem = NowPlayingCodec.Proto.parse(
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(withoutImage.bytes(9)).bytes(3)).bytes(2));
        assertNull(oldItem.bytes(3));
        var image = new NowPlayingCodec.State(
                text.playerId(), text.bundle(), text.appName(), text.title(), text.artist(), text.album(),
                text.durationMs(), 1000, 1, 700000002, text.commands(), text.repeat(), text.shuffle(), text.volume(),
                old.artwork());
        var out = s.update(image);
        assertEquals(1, out.dictionaries().size());
        var message = protocol(out.dictionaries().get(0));
        assertEquals(4, message.integer(1, 0));
        assertNull(message.bytes(2));
        var item = NowPlayingCodec.Proto.parse(
                NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(message.bytes(9)).bytes(3)).bytes(2));
        assertEquals(oldItem.text(1, ""), item.text(1, ""));
        assertArrayEquals(image.artwork(), item.bytes(3));
        assertTrue(s.update(image).dictionaries().isEmpty());
    }

    @Test
    public void largeArtworkUsesSmallIdsDictionariesAndReassemblesCompleteNativeMessages() {
        var s = connected();
        var fixture = state();
        byte[] image = BridgeTestBytes.repeated(7, 40000);
        var large = new NowPlayingCodec.State(
                fixture.playerId(), fixture.bundle(), fixture.appName(), fixture.title(),
                fixture.artist(), fixture.album(), fixture.durationMs(), fixture.positionMs(), fixture.rate(),
                fixture.timestamp(), fixture.commands(), fixture.repeat(), fixture.shuffle(), fixture.volume(), image);
        s.update(large);
        var out = s.receive(
                envelope("RemoteControl", NowPlayingCodec.frame(NowPlayingCodec.protocol(15, 20, new byte[0], "hello"))),
                100);
        var stream = new ByteArrayOutputStream();
        for (byte[] dictionary : out.dictionaries()) {
            assertTrue(dictionary.length < IdsSocketPairCodec.FRAGMENT_FRAME_LIMIT);
            byte[] data = (byte[]) NowPlayingCodec.dictionary(dictionary).get("data");
            assertTrue(data.length <= 4096);
            stream.writeBytes(data);
        }
        var input = ByteBuffer.wrap(stream.toByteArray());
        boolean stateSeen = false;
        boolean artworkSeen = false;
        while (input.hasRemaining()) {
            int length = (int) NowPlayingCodec.varint(input);
            byte[] message = new byte[length];
            input.get(message);
            var p = NowPlayingCodec.Proto.parse(message);
            if (p.integer(1, 0) == 4) {
                var item = NowPlayingCodec.Proto.parse(
                        NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(p.bytes(9)).bytes(3)).bytes(2));
                assertArrayEquals(image, item.bytes(3));
                stateSeen = true;
                artworkSeen = true;
            }
            assertNotEquals(5, p.integer(1, 0));
            assertNotEquals(56, p.integer(1, 0));
        }
        assertTrue(stateSeen);
        assertTrue(artworkSeen);
    }

    @Test
    public void jpegArtworkCarriesItsActualDimensionsAlongsideItsStableIdentifier() {
        byte[] jpeg = {
            (byte) 255, (byte) 216, (byte) 255, (byte) 224, 0, 4, 0, 0, (byte) 255, (byte) 192, 0, 17, 8, 0, (byte) 144,
            1, 0, 3, 1, 17, 0, 2, 17, 0, 3, 17, 0, (byte) 255, (byte) 217
        };
        assertArrayEquals(new int[]{256, 144}, NowPlayingCodec.jpegDimensions(jpeg));
        var old = state();
        var s = new NowPlayingCodec.State(
                old.playerId(), old.bundle(), old.appName(), old.title(), old.artist(), old.album(),
                old.durationMs(), old.positionMs(), old.rate(), old.timestamp(), old.commands(), old.repeat(),
                old.shuffle(), old.volume(), jpeg);
        var item = NowPlayingCodec.Proto.parse(NowPlayingCodec.Proto.parse(NowPlayingCodec.updateContentItem(s)).bytes(1));
        var metadata = NowPlayingCodec.Proto.parse(item.bytes(2));
        assertEquals(256, metadata.integer(77, 0));
        assertEquals(144, metadata.integer(78, 0));
        assertEquals(item.text(1, ""), metadata.text(80, ""));
        assertArrayEquals(jpeg, item.bytes(3));
        jpeg[9] = (byte) 194;
        assertArrayEquals(new int[]{256, 144}, NowPlayingCodec.jpegDimensions(jpeg));
    }

    @Test
    public void malformedOrTruncatedArtworkCannotSupplyInvalidDimensions() {
        assertArrayEquals(new int[]{0, 0}, NowPlayingCodec.jpegDimensions(new byte[0]));
        assertArrayEquals(new int[]{0, 0}, NowPlayingCodec.jpegDimensions(state().artwork()));
        assertArrayEquals(
                new int[]{0, 0},
                NowPlayingCodec.jpegDimensions(new byte[]{(byte) 255, (byte) 216, (byte) 255, (byte) 192, 0, 17, 8, 0, 1}));
    }

    @Test
    public void malformedEnvelopePreservesExistingPendingControlsOnLiveSession() {
        var s = connected();
        byte[] pause = NowPlayingCodec.frame(
                NowPlayingCodec.protocol(1, 6, new NowPlayingCodec.Pb().integer(1, 2).data(), "pause"));
        var out = s.receive(envelope("RemoteControl", pause), 100);
        assertEquals(1, out.controls().size());
        var control = NowPlayingCodec.dictionary(out.controls().get(0));
        // A later malformed packet must not wipe already-dispatched pending requests.
        assertThrows(IllegalArgumentException.class, () -> s.receive(new byte[]{1, 2, 3}, 150));
        byte[] result = AppleBinaryPropertyList.encode(Map.of(
                "epoch", EPOCH.toString(),
                "request", control.get("request"),
                "success", true,
                "volume", false));
        var answer = s.result(result, 200);
        assertEquals(1, answer.dictionaries().size());
        assertEquals("pause", protocol(answer.dictionaries().get(0)).text(2, ""));
        assertTrue(CompanionProtocolProfile.IOS_LEGACY_S3.usesCompatibility21Bulletins());
        assertFalse(CompanionProtocolProfile.IOS_26_2.usesCompatibility21Bulletins());
        assertFalse(CompanionProtocolProfile.IOS_26_6.usesCompatibility21Bulletins());
        assertFalse(CompanionProtocolProfile.IOS_27_0_1.usesCompatibility21Bulletins());
    }

    // --- NowPlayingSnapshotBuffer ---

    @Test
    public void hundredRapidSkipsPublishCurrentTextAndOnlyTheFinalImage() {
        var buffer = new NowPlayingSnapshotBuffer();
        for (int i = 0; i < 100; i++) {
            long now = i * 200L;
            buffer.update(state(i, 0, 1, i), now);
            var next = buffer.next(now);
            assertEquals("Fixture track " + i, next.title());
            assertEquals(0, next.artwork().length);
            buffer.accepted(next);
            assertEquals(NowPlayingSnapshotBuffer.ARTWORK_SETTLE_MS, buffer.artworkDelay(now));
        }
        long due = 99 * 200L + NowPlayingSnapshotBuffer.ARTWORK_SETTLE_MS;
        assertNull(buffer.next(due - 1));
        var finalTrack = buffer.next(due);
        assertEquals("Fixture track 99", finalTrack.title());
        assertArrayEquals(new byte[]{99}, finalTrack.artwork());
        buffer.accepted(finalTrack);
        assertNull(buffer.next(due + 1));
        assertEquals(-1, buffer.artworkDelay(due + 1));
    }

    @Test
    public void callbacksAndControlsDoNotPostponeArtworkOrClearAnExistingImage() {
        var buffer = new NowPlayingSnapshotBuffer();
        buffer.update(state(1, 0, 1, 1), 0);
        buffer.accepted(buffer.next(0));
        buffer.update(state(1, 100, 0, 1), 100);
        var paused = buffer.next(100);
        assertEquals(0, paused.rate(), 0);
        buffer.accepted(paused);
        assertEquals(650, buffer.artworkDelay(100));
        buffer.update(state(1, 200, 0, 1), 700);
        var image = buffer.next(750);
        assertArrayEquals(new byte[]{1}, image.artwork());
        buffer.accepted(image);
        buffer.update(state(1, 200, 1, 1), 800);
        assertArrayEquals(new byte[]{1}, buffer.next(800).artwork());
    }

    @Test
    public void lateOrReplacedArtworkUsesNewestBytesAndRejectedSendRemainsPending() {
        var buffer = new NowPlayingSnapshotBuffer();
        buffer.update(state(1, 0, 1, -1), 0);
        buffer.accepted(buffer.next(0));
        buffer.update(state(1, 100, 1, 1), 100);
        assertNull(buffer.next(100));
        buffer.update(state(1, 200, 1, 2), 200);
        assertNull(buffer.next(850));
        assertArrayEquals(new byte[]{2}, buffer.next(950).artwork());
        assertArrayEquals(new byte[]{2}, buffer.next(1000).artwork()); // No local acceptance: retry newest state.
        buffer.reset();
        assertNull(buffer.next(2000));
        assertEquals(-1, buffer.artworkDelay(2000));
    }

    // --- CarPlayHandoffDecision ---

    @Test
    public void directHalRequiresCleanStockOffState() {
        assertEquals(
                CarPlayHandoffDecision.Mode.DIRECT_HAL,
                CarPlayHandoffDecision.decide(true, false, false, false, false, false));
        assertEquals(
                CarPlayHandoffDecision.Mode.REFUSE,
                CarPlayHandoffDecision.decide(true, false, true, true, true, true));
    }

    @Test
    public void cooperativeModeRequiresEveryCarPlayReadinessGate() {
        assertEquals(
                CarPlayHandoffDecision.Mode.COOPERATIVE_CARPLAY,
                CarPlayHandoffDecision.decide(false, true, true, true, true, false));
        assertEquals(
                CarPlayHandoffDecision.Mode.REFUSE,
                CarPlayHandoffDecision.decide(false, true, true, false, true, false));
        assertEquals(
                CarPlayHandoffDecision.Mode.REFUSE,
                CarPlayHandoffDecision.decide(false, true, false, true, true, false));
    }

    @Test
    public void transitionalBluetoothStateIsAlwaysRefused() {
        assertEquals(
                CarPlayHandoffDecision.Mode.REFUSE,
                CarPlayHandoffDecision.decide(false, false, true, true, true, false));
    }
}
