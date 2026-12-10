package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import org.junit.Test;

public class NativeAutoUnlockStsSessionTest {
    private final Map<String, byte[]> vector = SyntheticUnlockFixtures.pairing(true);

    @Test public void producesTheExpectedFinalPacketForTheSyntheticPeer() {
        try (var session = session()) {
            assertArrayEquals(bytes("firstPacket"), session.start());
            try (var finish = session.finish(bytes("response"))) {
                assertArrayEquals(bytes("finalPacket"), finish.packet());
                assertArrayEquals(bytes("secret"), finish.peerSecret());
            }
        }
    }

    @Test public void changedPeerSignatureConsumesTheAttempt() {
        try (var session = session()) {
            session.start();
            byte[] changed = bytes("response"); changed[39] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> session.finish(changed));
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test public void rejectsResponseSignedByAnUntrustedPeer() {
        byte[] wrongPeer = bytes("peerRecord");
        byte[] otherPublic = new byte[32];
        org.bouncycastle.math.ec.rfc8032.Ed25519.generatePublicKey(new byte[32], 0, otherPublic, 0);
        System.arraycopy(otherPublic, 0, wrongPeer, 41, 32);
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, bytes("signingSeed"), wrongPeer, fixedRandom())) {
            session.start();
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test public void oldResponseCannotAuthenticateAFreshEphemeralKey() {
        byte[] otherPrivate = bytes("ephemeralPrivate"); otherPrivate[7] ^= 1;
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, bytes("signingSeed"), bytes("peerRecord"), fixedRandom(otherPrivate))) {
            assertFalse(Arrays.equals(bytes("firstPacket"), session.start()));
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test public void rejectsZeroAgreementAndMalformedDer() {
        byte[] lowOrder = bytes("response"); Arrays.fill(lowOrder, 5, 37, (byte) 0);
        assertRejected(lowOrder);
        lowOrder[5] = 1; assertRejected(lowOrder);
        for (int offset : new int[]{0, 1, 2, 3, 4, 37, 38, 103, 104}) {
            byte[] changed = bytes("response"); changed[offset] ^= 1;
            assertRejected(changed);
        }
        assertRejected(null);
        assertRejected(new byte[0]);
        assertRejected(Arrays.copyOf(bytes("response"), 136));
        assertRejected(Arrays.copyOf(bytes("response"), 138));
    }

    @Test public void completionCannotBeReplayedAndClosePreventsReuse() {
        try (var session = session()) {
            session.start();
            try (var finish = session.finish(bytes("response"))) {
                finish.close();
                assertThrows(IllegalArgumentException.class, finish::packet);
                assertThrows(IllegalArgumentException.class, finish::peerSecret);
            }
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
            assertThrows(IllegalArgumentException.class, session::start);
        }
        try (var session = session()) {
            session.close();
            assertThrows(IllegalArgumentException.class, session::start);
        }
    }

    @Test public void outOfOrderCallsConsumeTheAttempt() {
        try (var session = session()) {
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
            assertThrows(IllegalArgumentException.class, session::start);
        }
        try (var session = session()) {
            session.start();
            assertThrows(IllegalArgumentException.class, session::start);
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test public void buffersRemainIsolatedAndDiagnosticsContainNoValues() {
        byte[] seed = bytes("signingSeed"), peer = bytes("peerRecord"), response = bytes("response");
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, seed, peer, fixedRandom())) {
            Arrays.fill(seed, (byte) 0); Arrays.fill(peer, (byte) 0);
            byte[] first = session.start(); Arrays.fill(first, (byte) 0);
            try (var finish = session.finish(response)) {
                byte[] packet = finish.packet(), secret = finish.peerSecret();
                Arrays.fill(packet, (byte) 0); Arrays.fill(secret, (byte) 0);
                assertArrayEquals(bytes("finalPacket"), finish.packet());
                assertArrayEquals(bytes("secret"), finish.peerSecret());
                assertEquals("NativeAutoUnlockSts[valuesRedacted=true]", session.toString());
                assertEquals("NativeAutoUnlockStsFinish[valuesRedacted=true]", finish.toString());
            }
        }
        assertArrayEquals(bytes("response"), response);
    }

    @Test public void responderMatchesTheSyntheticTranscriptAndVerifiesFinish() {
        Map<String, byte[]> responder = responderVector();
        try (var session = responderSession(responder)) {
            byte[] first = bytes(responder, "firstPacket"), secret = bytes(responder, "secret");
            assertArrayEquals(bytes(responder, "response"), session.respond(first, secret));
            assertArrayEquals(bytes(responder, "firstPacket"), first);
            assertArrayEquals(bytes(responder, "secret"), secret);
            session.verifyFinal(bytes(responder, "finalPacket"));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
    }
    @Test public void responderRangingTokenMatchesTheSyntheticTranscriptAndRequiresVerifiedFinish() {
        var vector = responderVector();
        try(var session=responderSession(vector)) {
            assertArrayEquals(bytes(vector,"response"),session.respond(bytes(vector,"firstPacket"),bytes(vector,"secret")));
            byte[] token=session.finishResponder(bytes(vector,"finalPacket"));
            try { assertArrayEquals(bytes(vector,"sessionToken"),token); }finally { Arrays.fill(token,(byte)0); }
            assertThrows(IllegalArgumentException.class,()->session.finishResponder(bytes(vector,"finalPacket")));
        }
        try(var session=responderSession(vector)) {
            session.respond(bytes(vector,"firstPacket"),bytes(vector,"secret"));
            byte[] changed=bytes(vector,"finalPacket");changed[4]^=1;
            assertThrows(IllegalArgumentException.class,()->session.finishResponder(changed));
        }
    }

    @Test public void responderRejectsChangedSignatureAndConsumesTheAttempt() {
        Map<String, byte[]> responder = responderVector();
        try (var session = responderSession(responder)) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            byte[] changed = bytes(responder, "finalPacket"); changed[4] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(changed));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
        byte[] otherPrivate = bytes(responder, "ephemeralPrivate"); otherPrivate[8] ^= 1;
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                bytes(responder, "signingSeed"), bytes(responder, "peerRecord"), fixedRandom(otherPrivate))) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
    }

    @Test public void responderRejectsMalformedOrLowOrderFirstPacket() {
        Map<String, byte[]> responder = responderVector();
        byte[] lowOrder = bytes(responder, "firstPacket"); Arrays.fill(lowOrder, 4, 36, (byte) 0);
        for (byte[] bad : new byte[][]{null, new byte[0], lowOrder,
                Arrays.copyOf(bytes(responder, "firstPacket"), 35), Arrays.copyOf(bytes(responder, "firstPacket"), 37)}) {
            try (var session = responderSession(responder)) {
                assertThrows(IllegalArgumentException.class, () -> session.respond(bad, bytes(responder, "secret")));
                assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret")));
            }
        }
        for (int offset = 0; offset < 4; offset++) {
            byte[] changed = bytes(responder, "firstPacket"); changed[offset] ^= 1;
            try (var session = responderSession(responder)) {
                assertThrows(IllegalArgumentException.class, () -> session.respond(changed, bytes(responder, "secret")));
            }
        }
        try (var session = responderSession(responder)) {
            assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), new byte[31]));
        }
    }

    @Test public void rolesCannotBeConfusedAndResponderCannotRepeat() {
        Map<String, byte[]> responder = responderVector();
        try (var session = session()) {
            assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret")));
            assertThrows(IllegalArgumentException.class, session::start);
        }
        try (var session = responderSession(responder)) {
            assertThrows(IllegalArgumentException.class, session::start);
        }
        try (var session = responderSession(responder)) {
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
        try (var session = responderSession(responder)) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret")));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
        try (var session = responderSession(responder)) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test public void responderRejectsMalformedFinalPacket() {
        Map<String, byte[]> responder = responderVector();
        for (int offset = 0; offset < 4; offset++) {
            try (var session = responderSession(responder)) {
                session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
                byte[] changed = bytes(responder, "finalPacket"); changed[offset] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(changed));
            }
        }
        for (byte[] bad : new byte[][]{null, new byte[0], new byte[67], new byte[69]}) {
            try (var session = responderSession(responder)) {
                session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
                assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bad));
            }
        }
    }

    private void assertRejected(byte[] response) {
        try (var session = session()) {
            session.start();
            assertThrows(IllegalArgumentException.class, () -> session.finish(response));
        }
    }
    private NativeAutoUnlockStsSession session() {
        return new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, bytes("signingSeed"), bytes("peerRecord"), fixedRandom());
    }
    private Map<String, byte[]> responderVector() {
        return SyntheticUnlockFixtures.pairing(false);
    }
    private NativeAutoUnlockStsSession responderSession(Map<String, byte[]> responder) {
        return new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                bytes(responder, "signingSeed"), bytes(responder, "peerRecord"), fixedRandom(bytes(responder, "ephemeralPrivate")));
    }
    private SecureRandom fixedRandom() { return fixedRandom(bytes("ephemeralPrivate")); }
    private SecureRandom fixedRandom(byte[] value) { return SyntheticUnlockFixtures.fixedRandom(value); }
    private byte[] bytes(String key) { return bytes(vector, key); }
    private byte[] bytes(Map<String, byte[]> source, String key) { return source.get(key).clone(); }
}
