package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.junit.Test;

public final class NativeAutoUnlockStsSessionTest {

    // --- NativeAutoUnlockStsSessionTest ---

    private final Map<String, byte[]> vector = SyntheticUnlockFixtures.pairing(true);

    @Test
    public void producesTheExpectedFinalPacketForTheSyntheticPeer() {
        try (var session = session()) {
            assertArrayEquals(bytes("firstPacket"), session.start());
            try (var finish = session.finish(bytes("response"))) {
                assertArrayEquals(bytes("finalPacket"), finish.packet());
                assertArrayEquals(bytes("secret"), finish.peerSecret());
            }
        }
    }

    @Test
    public void changedPeerSignatureConsumesTheAttempt() {
        try (var session = session()) {
            session.start();
            byte[] changed = bytes("response");
            changed[39] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> session.finish(changed));
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test
    public void rejectsResponseSignedByAnUntrustedPeer() {
        byte[] wrongPeer = bytes("peerRecord");
        byte[] otherPublic = new byte[32];
        Ed25519.generatePublicKey(new byte[32], 0, otherPublic, 0);
        System.arraycopy(otherPublic, 0, wrongPeer, 41, 32);
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, bytes("signingSeed"), wrongPeer, fixedRandom())) {
            session.start();
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test
    public void oldResponseCannotAuthenticateAFreshEphemeralKey() {
        byte[] otherPrivate = bytes("ephemeralPrivate");
        otherPrivate[7] ^= 1;
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, bytes("signingSeed"), bytes("peerRecord"), fixedRandom(otherPrivate))) {
            assertFalse(Arrays.equals(bytes("firstPacket"), session.start()));
            assertThrows(IllegalArgumentException.class, () -> session.finish(bytes("response")));
        }
    }

    @Test
    public void rejectsZeroAgreementAndMalformedDer() {
        byte[] lowOrder = bytes("response");
        Arrays.fill(lowOrder, 5, 37, (byte) 0);
        assertRejected(lowOrder);
        lowOrder[5] = 1;
        assertRejected(lowOrder);
        for (int offset : new int[]{0, 1, 2, 3, 4, 37, 38, 103, 104}) {
            byte[] changed = bytes("response");
            changed[offset] ^= 1;
            assertRejected(changed);
        }
        assertRejected(null);
        assertRejected(new byte[0]);
        assertRejected(Arrays.copyOf(bytes("response"), 136));
        assertRejected(Arrays.copyOf(bytes("response"), 138));
    }

    @Test
    public void completionCannotBeReplayedAndClosePreventsReuse() {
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

    @Test
    public void outOfOrderCallsConsumeTheAttempt() {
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

    @Test
    public void buffersRemainIsolatedAndDiagnosticsContainNoValues() {
        byte[] seed = bytes("signingSeed");
        byte[] peer = bytes("peerRecord");
        byte[] response = bytes("response");
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.INITIATOR, seed, peer, fixedRandom())) {
            BridgeTestBytes.wipeAll(seed, peer);
            byte[] first = session.start();
            BridgeTestBytes.wipe(first);
            try (var finish = session.finish(response)) {
                byte[] packet = finish.packet();
                byte[] secret = finish.peerSecret();
                BridgeTestBytes.wipeAll(packet, secret);
                assertArrayEquals(bytes("finalPacket"), finish.packet());
                assertArrayEquals(bytes("secret"), finish.peerSecret());
                assertEquals("NativeAutoUnlockSts[valuesRedacted=true]", session.toString());
                assertEquals("NativeAutoUnlockStsFinish[valuesRedacted=true]", finish.toString());
            }
        }
        assertArrayEquals(bytes("response"), response);
    }

    @Test
    public void responderMatchesTheSyntheticTranscriptAndVerifiesFinish() {
        Map<String, byte[]> responder = responderVector();
        try (var session = responderSession(responder)) {
            byte[] first = bytes(responder, "firstPacket");
            byte[] secret = bytes(responder, "secret");
            assertArrayEquals(bytes(responder, "response"), session.respond(first, secret));
            assertArrayEquals(bytes(responder, "firstPacket"), first);
            assertArrayEquals(bytes(responder, "secret"), secret);
            session.verifyFinal(bytes(responder, "finalPacket"));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
    }

    @Test
    public void responderRangingTokenMatchesTheSyntheticTranscriptAndRequiresVerifiedFinish() {
        var responder = responderVector();
        try (var session = responderSession(responder)) {
            assertArrayEquals(bytes(responder, "response"), session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret")));
            byte[] token = session.finishResponder(bytes(responder, "finalPacket"));
            try {
                assertArrayEquals(bytes(responder, "sessionToken"), token);
            } finally {
                BridgeTestBytes.wipe(token);
            }
            assertThrows(IllegalArgumentException.class, () -> session.finishResponder(bytes(responder, "finalPacket")));
        }
        try (var session = responderSession(responder)) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            byte[] changed = bytes(responder, "finalPacket");
            changed[4] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> session.finishResponder(changed));
        }
    }

    @Test
    public void responderRejectsChangedSignatureAndConsumesTheAttempt() {
        Map<String, byte[]> responder = responderVector();
        try (var session = responderSession(responder)) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            byte[] changed = bytes(responder, "finalPacket");
            changed[4] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(changed));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
        byte[] otherPrivate = bytes(responder, "ephemeralPrivate");
        otherPrivate[8] ^= 1;
        try (var session = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                bytes(responder, "signingSeed"), bytes(responder, "peerRecord"), fixedRandom(otherPrivate))) {
            session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
            assertThrows(IllegalArgumentException.class, () -> session.verifyFinal(bytes(responder, "finalPacket")));
        }
    }

    @Test
    public void responderRejectsMalformedOrLowOrderFirstPacket() {
        Map<String, byte[]> responder = responderVector();
        byte[] lowOrder = bytes(responder, "firstPacket");
        Arrays.fill(lowOrder, 4, 36, (byte) 0);
        for (byte[] bad : new byte[][]{null, new byte[0], lowOrder,
                Arrays.copyOf(bytes(responder, "firstPacket"), 35), Arrays.copyOf(bytes(responder, "firstPacket"), 37)}) {
            try (var session = responderSession(responder)) {
                assertThrows(IllegalArgumentException.class, () -> session.respond(bad, bytes(responder, "secret")));
                assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret")));
            }
        }
        for (int offset = 0; offset < 4; offset++) {
            byte[] changed = bytes(responder, "firstPacket");
            changed[offset] ^= 1;
            try (var session = responderSession(responder)) {
                assertThrows(IllegalArgumentException.class, () -> session.respond(changed, bytes(responder, "secret")));
            }
        }
        try (var session = responderSession(responder)) {
            assertThrows(IllegalArgumentException.class, () -> session.respond(bytes(responder, "firstPacket"), new byte[31]));
        }
    }

    @Test
    public void rolesCannotBeConfusedAndResponderCannotRepeat() {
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

    @Test
    public void responderRejectsMalformedFinalPacket() {
        Map<String, byte[]> responder = responderVector();
        for (int offset = 0; offset < 4; offset++) {
            try (var session = responderSession(responder)) {
                session.respond(bytes(responder, "firstPacket"), bytes(responder, "secret"));
                byte[] changed = bytes(responder, "finalPacket");
                changed[offset] ^= 1;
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

    private SecureRandom fixedRandom() {
        return fixedRandom(bytes("ephemeralPrivate"));
    }

    private SecureRandom fixedRandom(byte[] value) {
        return SyntheticUnlockFixtures.fixedRandom(value);
    }

    private byte[] bytes(String key) {
        return bytes(vector, key);
    }

    private byte[] bytes(Map<String, byte[]> source, String key) {
        return source.get(key).clone();
    }

    // --- NativeAutoUnlockAuthenticationTest ---

    /** Native escrow-mode transcript uses discarded synthetic keys, never the Watch's vault. */
    private final Map<String, byte[]> authVector = SyntheticUnlockFixtures.authentication();

    private byte[] authBytes(String key) {
        return authVector.get(key).clone();
    }

    private NativeAutoUnlockStsSession authExchange() {
        return new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                authBytes("signingSeed"), authBytes("peerRecord"),
                DeterministicSecureRandom.fixed(authBytes("ephemeralPrivate")));
    }

    private void authRespond(NativeAutoUnlockStsSession exchange) {
        assertArrayEquals(authBytes("response"), exchange.respond(authBytes("firstPacket"), authBytes("secret")));
    }

    @Test
    public void verifiesTheNativeWatchRoleSignatureAndSavedSecretBeforeReleasingTheSessionToken() {
        try (var exchange = authExchange()) {
            authRespond(exchange);
            byte[] token = exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret"));
            try {
                assertArrayEquals(authBytes("sessionToken"), token);
            } finally {
                BridgeTestBytes.wipe(token);
            }
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret")));
        }
    }

    @Test
    public void validSignatureWithoutTheCorrectSavedSecretCannotCompleteAuthentication() {
        try (var exchange = authExchange()) {
            authRespond(exchange);
            byte[] wrong = authBytes("previousSecret");
            wrong[0] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), wrong));
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret")));
        }
    }

    @Test
    public void changedSignatureSecretCiphertextAndTruncatedPacketsConsumeTheAttempt() {
        for (int offset : new int[]{0, 1, 2, 3, 4, 67, 68, 69, 70, 101}) {
            try (var exchange = authExchange()) {
                authRespond(exchange);
                byte[] packet = authBytes("finalPacket");
                packet[offset] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(packet, authBytes("previousSecret")));
                assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret")));
            }
        }
        for (int length : new int[]{0, 68, 101, 103}) {
            try (var exchange = authExchange()) {
                authRespond(exchange);
                byte[] packet = Arrays.copyOf(authBytes("finalPacket"), length);
                assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(packet, authBytes("previousSecret")));
            }
        }
    }

    @Test
    public void pairingAndAuthenticationPacketsCannotSubstituteForEachOther() {
        try (var exchange = authExchange()) {
            authRespond(exchange);
            assertThrows(IllegalArgumentException.class, () -> exchange.finishResponder(authBytes("finalPacket")));
        }
        byte[] pairing = Arrays.copyOf(authBytes("finalPacket"), 68);
        pairing[1] = 0x42;
        try (var exchange = authExchange()) {
            authRespond(exchange);
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(pairing, authBytes("previousSecret")));
        }
        for (byte[] secret : new byte[][]{null, new byte[31], new byte[33]}) {
            try (var exchange = authExchange()) {
                authRespond(exchange);
                assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), secret));
            }
        }
    }

    @Test
    public void aPreviousSessionsProofCannotCompleteANewEphemeralExchange() {
        try (var exchange = new NativeAutoUnlockStsSession(NativeAutoUnlockStsSession.Role.RESPONDER,
                authBytes("signingSeed"), authBytes("peerRecord"), new SecureRandom())) {
            exchange.respond(authBytes("firstPacket"), authBytes("secret"));
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret")));
        }
        try (var exchange = authExchange()) {
            assertThrows(IllegalArgumentException.class, () -> exchange.finishAuthentication(authBytes("finalPacket"), authBytes("previousSecret")));
        }
    }
}
