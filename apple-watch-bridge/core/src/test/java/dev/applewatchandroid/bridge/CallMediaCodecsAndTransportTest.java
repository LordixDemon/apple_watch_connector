package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.junit.Test;

public class CallMediaCodecsAndTransportTest {
    static final long SYNTHETIC_SSRC = 0xa19c73d5L;

    private final byte[] opus = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
    private final UUID session = UUID.randomUUID();
    private final String guid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
    private final byte[] local = new byte[16];
    private final byte[] remote = new byte[16];

    public CallMediaCodecsAndTransportTest() {
        local[0] = (byte) 0xfd;
        local[15] = 1;
        remote[0] = (byte) 0xfd;
        remote[15] = 2;
    }

    static byte[] syntheticOpusOffer() throws IOException {
        byte[] audio = new CallProtoWire.Pb().integer(1, SYNTHETIC_SSRC).integer(2, 1).integer(4, 64).data();
        byte[] raw = new CallProtoWire.Pb()
                .bytes(3, audio)
                .text(6, "Test-q6ZtC4W8mJ2Y")
                .integer(14, 2)
                .integer(16, 2)
                .data();
        return compressed(raw);
    }

    private static byte[] compressed(byte[] raw) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new DeflaterOutputStream(out)) {
            zip.write(raw);
        }
        return out.toByteArray();
    }

    private CallMediaRtpCodec sender() {
        return new CallMediaRtpCodec(0x10203040L, 2, 65535, 0xffff_ff00L);
    }

    private CallMediaRtpCodec receiver() {
        return new CallMediaRtpCodec(2, 0x10203040L, 0, 0);
    }

    private IdsControlChannelCodec.SetupEncryptedChannelMessage request(
            String account, String topic, String name, int protocol) {
        return new IdsControlChannelCodec.SetupEncryptedChannelMessage(
                protocol, 49160, 61314, guid, null, account, topic, name, 0x10203040L, 65535, new byte[60]);
    }

    private IdsControlChannelCodec.SetupEncryptedChannelMessage request() {
        return request("account", CallRelayCodec.TOPIC, session.toString(), 17);
    }

    private NormalLinkPipeSession.DeliveredIp packet(
            byte[] source,
            byte[] destination,
            int sourcePort,
            int destinationPort,
            OrdinaryIkeAuth.DataClass dataClass,
            boolean esp,
            int value) {
        return new NormalLinkPipeSession.DeliveredIp(
                dataClass,
                esp,
                Ipv6UdpPacketCodec.encode(
                        source, destination, sourcePort, destinationPort, new byte[]{(byte) value}));
    }

    // --- CallMediaPacketCodec ---

    @Test
    public void encodesAndDecodesSyntheticFramesAtAllLengthBoundaries() {
        int[] sizes = {2, 3, 152, 255, 256, 511, 767};
        byte[][] headers = {{2}, {3}, {(byte) 152}, {(byte) 255}, {0, 0}, {1, 127}, {1, (byte) 255}};
        var random = new Random(93471);
        for (int index = 0; index < sizes.length; index++) {
            byte[] frame = new byte[sizes[index]];
            random.nextBytes(frame);
            byte[] header = headers[index];
            byte[] expected = Arrays.copyOf(header, header.length + frame.length);
            System.arraycopy(frame, 0, expected, header.length, frame.length);
            assertArrayEquals(expected, CallMediaPacketCodec.encode(frame));
            var decoded = CallMediaPacketCodec.decode(expected);
            assertEquals(1, decoded.size());
            assertArrayEquals(frame, decoded.get(0));
        }
    }

    @Test
    public void preservesEveryFrameInOneNativeBundle() {
        byte[] a = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
        byte[] b = new byte[300];
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(CallMediaPacketCodec.encode(a));
        bytes.writeBytes(CallMediaPacketCodec.encode(b));
        var decoded = CallMediaPacketCodec.decode(bytes.toByteArray());
        assertEquals(2, decoded.size());
        assertArrayEquals(a, decoded.get(0));
        assertArrayEquals(b, decoded.get(1));
    }

    @Test
    public void truncationAndUnboundedFrameCountsAreRejected() {
        for (byte[] bytes : List.of(
                new byte[0], new byte[]{0}, new byte[]{1}, new byte[]{3, 1, 2}, new byte[]{0, 0, 1, 2})) {
            assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.decode(bytes));
        }
        assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.encode(new byte[1]));
        assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.encode(new byte[768]));
        var many = new ByteArrayOutputStream();
        for (int i = 0; i < 11; i++) {
            many.writeBytes(new byte[]{2, 1, 2});
        }
        assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.decode(many.toByteArray()));
    }

    @Test
    public void opusDurationsUseFrameConfigurationAndFrameCount() {
        assertEquals(20_000, CallMediaPacketCodec.durationUs(new byte[]{(byte) 0xf8, (byte) 0xff, (byte) 0xfe}));
        assertEquals(2500, CallMediaPacketCodec.durationUs(new byte[]{(byte) 0xe0, 0}));
        assertEquals(60_000, CallMediaPacketCodec.durationUs(new byte[]{0x18, 0}));
        assertEquals(120_000, CallMediaPacketCodec.durationUs(new byte[]{0x19, 0}));
        assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.durationUs(new byte[]{0x1b, 3}));
        assertThrows(IllegalArgumentException.class, () -> CallMediaPacketCodec.durationUs(new byte[]{(byte) 0xfb, 0}));
    }

    // --- CallMediaRtpCodec ---

    @Test
    public void opusUsesNative24kRtpClockAndWrapsTimestampAndSequence() {
        var sender = sender();
        var receiver = receiver();
        byte[] first = sender.encode(opus, 0);
        byte[] second = sender.encode(opus, 20_000);
        assertEquals(0xff, first[2] & 255);
        assertEquals(0xff, first[3] & 255);
        assertEquals(0, second[2]);
        assertEquals(0, second[3]);
        assertEquals(119 | 128, first[1] & 255);
        assertEquals(119, second[1] & 255);
        assertEquals(
                480L,
                (Integer.toUnsignedLong(ByteBuffer.wrap(second, 4, 4).getInt())
                        - Integer.toUnsignedLong(ByteBuffer.wrap(first, 4, 4).getInt()))
                        & 0xffff_ffffL);
        try (var a = receiver.decode(first).get(0);
                var b = receiver.decode(second).get(0)) {
            assertArrayEquals(opus, a.bytes());
            assertEquals(0, a.presentationUs());
            assertEquals(20_000, b.presentationUs());
        }
    }

    @Test
    public void duplicatesAndLatePacketsDoNotReachDecoder() {
        var sender = sender();
        var receiver = receiver();
        byte[] first = sender.encode(opus, 0);
        byte[] second = sender.encode(opus, 20_000);
        receiver.decode(first).get(0).close();
        assertTrue(receiver.decode(first).isEmpty());
        receiver.decode(second).get(0).close();
        assertTrue(receiver.decode(first).isEmpty());
    }

    @Test
    public void handlesRtpContributorsExtensionAndPaddingWithoutLeakingThemIntoOpus() {
        byte[] original = sender().encode(opus, 0);
        byte[] extended = new byte[31];
        byte[] framed = CallMediaPacketCodec.encode(opus);
        System.arraycopy(original, 0, extended, 0, 12);
        extended[0] = (byte) 0xb1; // padding, extension, one CSRC
        extended[16] = (byte) 0xbe;
        extended[17] = (byte) 0xde;
        extended[19] = 1;
        System.arraycopy(framed, 0, extended, 24, framed.length);
        extended[30] = 3;
        try (var audio = receiver().decode(extended).get(0)) {
            assertArrayEquals(opus, audio.bytes());
        }
        extended[19] = 127;
        assertThrows(IllegalArgumentException.class, () -> receiver().decode(extended));
    }

    @Test
    public void validatesNegotiatedSsrcAndRejectsTruncationBeforeChangingReceiveState() {
        var receiver = receiver();
        byte[] valid = sender().encode(opus, 0);
        byte[] foreign = valid.clone();
        foreign[8] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> receiver.decode(foreign));
        assertThrows(IllegalArgumentException.class, () -> receiver.decode(Arrays.copyOf(valid, 11)));
        try (var audio = receiver.decode(valid).get(0)) {
            assertArrayEquals(opus, audio.bytes());
        }
        byte[] rtcp = valid.clone();
        rtcp[1] = (byte) 200;
        assertTrue(receiver.decode(rtcp).isEmpty());
    }

    @Test
    public void multipleNativeFramesReachDecoderWithDistinctPresentationTimes() {
        byte[] first = sender().encode(opus, 0);
        byte[] framed = CallMediaPacketCodec.encode(opus);
        byte[] combined = Arrays.copyOf(first, first.length + framed.length);
        System.arraycopy(framed, 0, combined, first.length, framed.length);
        var audio = receiver().decode(combined);
        assertEquals(2, audio.size());
        assertEquals(0, audio.get(0).presentationUs());
        assertEquals(20_000, audio.get(1).presentationUs());
        audio.forEach(CallMediaRtpCodec.Audio::close);
    }

    @Test
    public void nativeBundledPacketTimestampsPreserveFramePacing() {
        byte[] framed = CallMediaPacketCodec.encode(opus);
        byte[] first = Arrays.copyOf(sender().encode(opus, 0), 12 + framed.length * 3);
        for (int n = 0; n < 3; n++) {
            System.arraycopy(framed, 0, first, 12 + n * framed.length, framed.length);
        }
        byte[] second = sender().encode(opus, 0);
        ByteBuffer.wrap(second, 2, 2).putShort((short) 0);
        ByteBuffer.wrap(second, 4, 4).putInt(ByteBuffer.wrap(first, 4, 4).getInt() + 1440);
        var receive = receiver();
        var a = receive.decode(first);
        var b = receive.decode(second);
        try {
            assertEquals(3, a.size());
            assertEquals(0, a.get(0).presentationUs());
            assertEquals(20_000, a.get(1).presentationUs());
            assertEquals(40_000, a.get(2).presentationUs());
            assertEquals(60_000, b.get(0).presentationUs());
            assertEquals(24_000, receive.observedClockRate());
        } finally {
            a.forEach(CallMediaRtpCodec.Audio::close);
            b.forEach(CallMediaRtpCodec.Audio::close);
        }
    }

    @Test
    public void observesPeerClockFromFrameDurationWithoutLoggingAudio() {
        var send = sender();
        var receive = receiver();
        byte[] first = send.encode(opus, 0);
        byte[] second = send.encode(opus, 20_000);
        receive.decode(first).forEach(CallMediaRtpCodec.Audio::close);
        receive.decode(second).forEach(CallMediaRtpCodec.Audio::close);
        assertEquals(24_000, receive.observedClockRate());
        receive = receiver();
        ByteBuffer.wrap(second, 4, 4).putInt(ByteBuffer.wrap(first, 4, 4).getInt() + 960);
        receive.decode(first).forEach(CallMediaRtpCodec.Audio::close);
        receive.decode(second).forEach(CallMediaRtpCodec.Audio::close);
        assertEquals(48_000, receive.observedClockRate());
    }

    // --- CallMediaNegotiationCodec ---

    @Test
    public void decodesSyntheticPeerOpusOffer() throws Exception {
        var offer = CallMediaNegotiationCodec.decode(syntheticOpusOffer());
        assertEquals(SYNTHETIC_SSRC, offer.ssrc());
        assertTrue(offer.supportsOpus());
        assertEquals(64, offer.payloadFlags());
        assertEquals(119, CallMediaNegotiationCodec.OPUS_PAYLOAD);
    }

    @Test
    public void encodedAudioBlobCarriesExpectedWireFields() throws Exception {
        byte[] encoded = CallMediaNegotiationCodec.opusBlob(SYNTHETIC_SSRC);
        try (var input = new InflaterInputStream(new ByteArrayInputStream(encoded))) {
            var blob = CallProtoWire.Proto.parse(input.readAllBytes());
            assertEquals(2, blob.integer(14, -1));
            assertEquals(2, blob.integer(16, -1));
            assertEquals("AppleWatchBridge/0.2", blob.text(6, ""));
            assertEquals(0, blob.integer(8, -1));
            var audio = CallProtoWire.Proto.parse(blob.bytes(3));
            assertEquals(SYNTHETIC_SSRC, audio.integer(1, -1));
            assertEquals(64, audio.integer(4, -1));
            for (int field : new int[]{2, 3, 5, 6}) {
                assertEquals(0, audio.integer(field, -1));
            }
        }
    }

    @Test
    public void pairedPhoneMediaReplyDisablesLegacySipWithoutAdvertisingExtraFeatures() throws Exception {
        byte[] encoded = CallMediaNegotiationCodec.opusBlob(SYNTHETIC_SSRC);
        try (var input = new InflaterInputStream(new ByteArrayInputStream(encoded))) {
            var blob = CallProtoWire.Proto.parse(input.readAllBytes());
            var faceTime = CallProtoWire.Proto.parse(blob.bytes(17));
            assertEquals(2, faceTime.integer(1, -1)); // Native SIPDisabled capability.
            assertEquals(0, faceTime.integer(2, -1));
            assertEquals(1, faceTime.integer(4, -1));
            assertEquals(0, faceTime.integer(5, -1));
        }
    }

    @Test
    public void mediaAnswerIsTypeZeroAndHasNoCallUuid() {
        byte[] answer = CallMediaNegotiationCodec.answer(SYNTHETIC_SSRC, 1_800_000_000_000L);
        var p = CallProtoWire.Proto.parse(answer);
        assertEquals(0, p.integer(1, -1));
        assertNull(p.bytes(2));
        assertEquals(3, p.integer(18, -1));
        assertEquals(1_800_000_000.0, p.decimal(22, 0), 0);
        assertTrue(CallMediaNegotiationCodec.fromRelay(answer).supportsOpus());
    }

    @Test
    public void truncatedTrailingAndOversizedCompressedBlobsAreRejected() throws Exception {
        byte[] valid = syntheticOpusOffer();
        assertThrows(
                IllegalArgumentException.class,
                () -> CallMediaNegotiationCodec.decode(Arrays.copyOf(valid, valid.length - 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> CallMediaNegotiationCodec.decode(Arrays.copyOf(valid, valid.length + 1)));
        byte[] oversized = compressed(new byte[16_385]);
        assertThrows(IllegalArgumentException.class, () -> CallMediaNegotiationCodec.decode(oversized));
        assertThrows(IllegalArgumentException.class, () -> CallMediaNegotiationCodec.decode(new byte[16_385]));
    }

    @Test
    public void codecAbsenceIsDistinctFromMalformedNegotiation() throws Exception {
        byte[] noOpus = new CallProtoWire.Pb()
                .bytes(3, new CallProtoWire.Pb().integer(1, 1).integer(4, 8).data())
                .integer(14, 2)
                .integer(16, 2)
                .data();
        assertFalse(CallMediaNegotiationCodec.decode(compressed(noOpus)).supportsOpus());
        assertThrows(
                IllegalArgumentException.class,
                () -> CallMediaNegotiationCodec.decode(compressed(new CallProtoWire.Pb().integer(14, 99).data())));
        assertThrows(IllegalArgumentException.class, () -> CallMediaNegotiationCodec.opusBlob(0x1_0000_0000L));
        assertThrows(IllegalArgumentException.class, () -> CallMediaNegotiationCodec.fromRelay(new byte[]{8, 2}));
    }

    @Test
    public void nativeMediaAnswerIncludesPeerCallInfoAlongsideTheCodecOffer() {
        byte[] answer = CallMediaNegotiationCodec.answer(SYNTHETIC_SSRC, 1);
        var invite = CallProtoWire.Proto.parse(CallProtoWire.Proto.parse(answer).bytes(37));
        assertNotNull(invite.bytes(2));
        assertNotNull(invite.bytes(3));
        var info = CallProtoWire.Proto.parse(invite.bytes(3));
        assertEquals(SYNTHETIC_SSRC, info.integer(1, 0));
        assertEquals(1, info.integer(2, 0));
        assertEquals("AppleWatchBridge", info.text(3, ""));
    }

    @Test
    public void callInfoCarriesExpectedWireFields() {
        var info = CallProtoWire.Proto.parse(CallMediaNegotiationCodec.callInfo(SYNTHETIC_SSRC));
        assertEquals(SYNTHETIC_SSRC, info.integer(1, -1));
        assertEquals(1, info.integer(2, -1));
        assertEquals("AppleWatchBridge", info.text(3, ""));
        assertEquals("2000.8.1.1.1", info.text(4, ""));
        assertEquals("Android16", info.text(5, ""));
        assertThrows(IllegalArgumentException.class, () -> CallMediaNegotiationCodec.callInfo(0));
        var answer = CallProtoWire.Proto.parse(CallMediaNegotiationCodec.answer(0, 1));
        var invite = CallProtoWire.Proto.parse(answer.bytes(37));
        assertEquals(1, CallProtoWire.Proto.parse(invite.bytes(3)).integer(1, 0));
    }

    // --- CallMediaTransportSession ---

    @Test
    public void unknownSessionsAndOtherServicesCannotOpenAudioPorts() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            assertNull(media.setup(request()));
            media.retain(Set.of(session));
            assertNull(media.setup(request("idstest", CallRelayCodec.TOPIC, session.toString(), 17)));
            assertNull(media.setup(
                    request("account", "com.apple.private.alloy.bulletindistributor", session.toString(), 17)));
            assertNull(media.setup(request("account", CallRelayCodec.TOPIC, UUID.randomUUID().toString(), 17)));
            assertNull(media.setup(request("account", CallRelayCodec.TOPIC, session + "-2", 17)));
            assertNull(media.setup(request("account", CallRelayCodec.TOPIC, session.toString(), 6)));
        }
    }

    @Test
    public void nativeEncryptedSetupExchangesContributionsWithoutWrappingModernUdpMedia() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            media.retain(Set.of(session));
            byte[] frame = media.setup(request());
            var reply = (IdsControlChannelCodec.SetupEncryptedChannelMessage)
                    IdsControlChannelCodec.decodeFramed(frame);
            assertEquals(17, reply.protocol);
            assertEquals(61314, reply.localPort);
            assertEquals(49160, reply.remotePort);
            assertEquals(guid, reply.forLocalGuid);
            assertNotEquals(guid, reply.remoteConnectionGuid);
            assertEquals(60, reply.keyMaterial.length);
            assertArrayEquals(frame, media.setup(request()));
            byte[] rtp = {(byte) 0x80, 119, 0, 1, 0, 0, 0, 0, 0x10, 0x20, 0x30, 0x40, 1, 2, 3};
            var udp = Ipv6UdpPacketCodec.decode(media.send(session, local, remote, rtp));
            assertArrayEquals(rtp, udp.data());
            assertEquals(61314, udp.sourcePort());
            assertEquals(49160, udp.destinationPort());
            udp.destroy();
            reply.destroy();
        }
    }

    @Test
    public void acceptsOnlyCurrentClassDProtectedExactPeerTuple() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            media.retain(Set.of(session));
            media.setup(request());
            assertFalse(media.accept(
                    packet(remote, local, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, false, 1), local, remote));
            assertFalse(media.accept(
                    packet(remote, local, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_C, true, 1), local, remote));
            assertFalse(media.accept(
                    packet(local, remote, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, true, 1), local, remote));
            assertFalse(media.accept(
                    packet(remote, local, 49161, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, true, 1), local, remote));
            assertTrue(media.accept(
                    packet(remote, local, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, true, 7), local, remote));
            var packets = media.drain();
            assertEquals(1, packets.size());
            assertEquals(session, packets.get(0).session());
            assertArrayEquals(new byte[]{7}, packets.get(0).bytes());
            packets.get(0).close();
        }
    }

    @Test
    public void staleCloseCannotKillCurrentSocketAndCallEndRemovesQueuedAudio() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            media.retain(Set.of(session));
            var reply = (IdsControlChannelCodec.SetupEncryptedChannelMessage)
                    IdsControlChannelCodec.decodeFramed(media.setup(request()));
            media.end(new IdsControlChannelCodec.CloseChannelMessage(
                    guid, UUID.randomUUID().toString(), "account", CallRelayCodec.TOPIC, session.toString()));
            assertNotNull(media.send(session, local, remote, new byte[]{1}));
            media.accept(
                    packet(remote, local, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, true, 7), local, remote);
            media.end(new IdsControlChannelCodec.CloseChannelMessage(
                    guid, reply.remoteConnectionGuid, "account", CallRelayCodec.TOPIC, session.toString()));
            assertTrue(media.drain().isEmpty());
            assertThrows(
                    IllegalArgumentException.class, () -> media.send(session, local, remote, new byte[]{1}));
            reply.destroy();
        }
    }

    @Test
    public void terminalCallAndNewEpochCannotKeepOldTransport() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            media.retain(Set.of(session));
            media.setup(request());
            media.retain(Set.of());
            assertNull(media.setup(request()));
            assertThrows(
                    IllegalArgumentException.class, () -> media.send(session, local, remote, new byte[]{1}));
        }
        try (var fresh = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            assertNull(fresh.setup(request()));
        }
    }

    @Test
    public void burstKeepsBoundedRecentDatagramsRatherThanOldAudioBacklog() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            media.retain(Set.of(session));
            media.setup(request());
            for (int i = 0; i < 100; i++) {
                assertTrue(media.accept(
                        packet(remote, local, 49160, 61314, OrdinaryIkeAuth.DataClass.CLASS_D, true, i),
                        local,
                        remote));
            }
            var packets = media.drain();
            assertEquals(8, packets.size());
            assertEquals(92, packets.get(0).bytes()[0]);
            assertEquals(99, packets.get(7).bytes()[0]);
            packets.forEach(CallMediaTransportSession.Datagram::close);
        }
    }

    @Test
    public void plainSetupStillRequiresExplicitCallAuthorizationAndCannotDowngradeExistingSetup() {
        try (var media = new CallMediaTransportSession(DeterministicSecureRandom.incrementing(1))) {
            var plain = new IdsControlChannelCodec.SetupChannelMessage(
                    2, 17, 49160, 61314, guid, null, "account", CallRelayCodec.TOPIC, session.toString(), null);
            assertNull(media.setup(plain));
            media.retain(Set.of(session));
            media.setup(request());
            assertNull(media.setup(plain));
            media.retain(Set.of());
            media.retain(Set.of(session));
            assertEquals(2, IdsControlChannelCodec.decodeFramed(media.setup(plain)).type);
        }
    }
}
