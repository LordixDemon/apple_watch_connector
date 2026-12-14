package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class NativeAutoUnlockExchangeTest {

    // --- NativeAutoUnlockEnrollmentExchangeTest ---

    private final UUID enrollSession = UUID.randomUUID();
    private final Map<String, byte[]> enrollVector = SyntheticUnlockFixtures.pairing(false);

    private byte[] enrollBytes(String key) {
        return enrollVector.get(key).clone();
    }

    private NativeAutoUnlockEnrollmentExchange enrollExchange() {
        return new NativeAutoUnlockEnrollmentExchange(enrollSession, enrollBytes("signingSeed"), enrollBytes("peerRecord"), enrollBytes("secret"),
                SyntheticUnlockFixtures.fixedRandom(enrollBytes("ephemeralPrivate")));
    }

    private byte[] enrollSetup(byte[] extension) {
        return NativeAutoUnlockKeyTransfer.sessionPacket(enrollSession, BridgeTestBytes.concat(
                new AppleKeychainWire().number(1, 3).data(3, enrollBytes("firstPacket")).number(8, 3).bytes(),
                extension));
    }

    private byte[] enrollLast(byte[] packet, int error) {
        return NativeAutoUnlockKeyTransfer.sessionPacket(enrollSession,
                new AppleKeychainWire().number(1, 1).number(3, error).data(4, packet).bytes());
    }

    @Test
    public void nativeWrappersCompleteTheSyntheticTranscriptAndReturnItsRangingToken() {
        try (var exchange = enrollExchange()) {
            byte[] response = exchange.response(enrollSetup(new byte[0]));
            NativeAutoUnlockEnrollmentExchange.requireStep(enrollSession, response);
            byte[] body = NativeAutoUnlockKeyTransfer.sessionPayload(response, enrollSession);
            var fields = AppleKeychainWire.fields(body);
            try {
                assertEquals(0, AppleKeychainWire.number(fields, 2));
                assertArrayEquals(enrollBytes("response"), AppleKeychainWire.data(fields, 3));
                assertArrayEquals(enrollBytes("secret"), exchange.secret());
                String command = NativeAutoUnlockWire.pairingStep(enrollSession, response);
                assertTrue(OperationalCommandPolicy.isAllowed(command));
                assertArrayEquals(response, NativeAutoUnlockWire.pairingStep(command));
                assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
            } finally {
                BridgeTestBytes.wipe(body);
                IdsMessageProtectionIdentity.wipeValues(fields);
            }
            byte[] token = exchange.finish(enrollLast(enrollBytes("finalPacket"), 0));
            try {
                assertArrayEquals(enrollBytes("sessionToken"), token);
            } finally {
                BridgeTestBytes.wipe(token);
            }
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(enrollLast(enrollBytes("finalPacket"), 0)));
        }
    }

    @Test
    public void nativeErrorsHashMismatchAndChangedPeerRecordNeverProduceAPairingStep() {
        for (byte[] extension : new byte[][]{
                new AppleKeychainWire().number(5, 125).bytes(), new AppleKeychainWire().number(6, 1).bytes(),
                new AppleKeychainWire().number(8, 2).bytes(), new AppleKeychainWire().number(99, 1).bytes(),
                new AppleKeychainWire().data(4, new byte[73]).bytes()}) {
            try (var exchange = enrollExchange()) {
                assertThrows(IllegalArgumentException.class, () -> exchange.response(enrollSetup(extension)));
                assertThrows(IllegalArgumentException.class, exchange::secret);
            }
        }
    }

    @Test
    public void anotherSessionOrOutOfOrderResponseConsumesTheExchange() {
        try (var exchange = enrollExchange()) {
            byte[] wrong = NativeAutoUnlockKeyTransfer.sessionPacket(UUID.randomUUID(),
                    new AppleKeychainWire().number(1, 3).data(3, enrollBytes("firstPacket")).bytes());
            assertThrows(IllegalArgumentException.class, () -> exchange.response(wrong));
            assertThrows(IllegalArgumentException.class, () -> exchange.response(enrollSetup(new byte[0])));
        }
        try (var exchange = enrollExchange()) {
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(enrollLast(enrollBytes("finalPacket"), 0)));
        }
    }

    @Test
    public void rejectedFinalOrChangedSignatureCannotReleaseRangingKey() {
        for (boolean nativeError : new boolean[]{true, false}) {
            try (var exchange = enrollExchange()) {
                exchange.response(enrollSetup(new byte[0]));
                byte[] packet = enrollBytes("finalPacket");
                if (!nativeError) {
                    packet[4] ^= 1;
                }
                assertThrows(IllegalArgumentException.class, () -> exchange.finish(enrollLast(packet, nativeError ? 102 : 0)));
                assertThrows(IllegalArgumentException.class, exchange::secret);
            }
        }
    }

    @Test
    public void finalTokenUsesNativeFieldFourAndStepGateCannotCarryOtherMessages() {
        try (var exchange = enrollExchange()) {
            byte[] step = exchange.response(enrollSetup(new byte[0]));
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnrollmentExchange.requireStep(UUID.randomUUID(), step));
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnrollmentExchange.requireStep(enrollSession, enrollSetup(new byte[0])));
            byte[] wrong = NativeAutoUnlockKeyTransfer.sessionPacket(enrollSession,
                    new AppleKeychainWire().data(3, enrollBytes("finalPacket")).bytes());
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(wrong));
        }
    }

    @Test
    public void invalidSecretAndClosedExchangeNeverProducePackets() {
        assertThrows(IllegalArgumentException.class,
                () -> new NativeAutoUnlockEnrollmentExchange(enrollSession, enrollBytes("signingSeed"), enrollBytes("peerRecord"), new byte[31], new SecureRandom()));
        var exchange = enrollExchange();
        exchange.close();
        exchange.close();
        assertThrows(IllegalArgumentException.class, () -> exchange.response(enrollSetup(new byte[0])));
        assertThrows(IllegalArgumentException.class, exchange::secret);
    }

    // --- NativeAutoUnlockKeyTransferTest ---

    private static final UUID LOCAL = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff");
    private static final UUID PEER = UUID.fromString("11223344-5566-4788-99aa-bbccddeeff00");

    private static byte[] wrapKeyTransfer(byte[] payload) {
        UUID fixed = UUID.fromString("a70c5eaf-f24f-48a7-b834-f5297000c7a2");
        return new AppleKeychainWire().number(1, 1).data(2, ByteBuffer.allocate(16)
                .putLong(fixed.getMostSignificantBits()).putLong(fixed.getLeastSignificantBits()).array()).data(3, payload).bytes();
    }

    private static byte[] keyTransferRequest(byte[] key, UUID target) {
        var wire = new AppleKeychainWire().number(1, 2).text(2, PEER.toString()).data(3, key).number(5, 1).number(7, 1).number(8, 1);
        if (target != null) {
            wire.text(6, target.toString());
        }
        return wrapKeyTransfer(wire.bytes());
    }

    @Test
    public void setupResponsesOnCompanionTransportRequireTheirOwnEnrollmentSession() {
        byte[] inner = new AppleKeychainWire().number(1, 1).data(3, new byte[36]).bytes();
        byte[] wire = new AppleKeychainWire().number(1, 1).data(2, ByteBuffer.allocate(16)
                .putLong(LOCAL.getMostSignificantBits()).putLong(LOCAL.getLeastSignificantBits()).array()).data(3, inner).bytes();
        assertArrayEquals(inner, NativeAutoUnlockKeyTransfer.sessionPayload(wire, LOCAL));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.sessionPayload(wire, PEER));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.sessionPayload(wire, null));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.request(wire, LOCAL));
    }

    @Test
    public void requestDecodesNativeThreeFieldWrapperAndValidatesTarget() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (UUID target : new UUID[]{null, LOCAL, PEER}) {
                try (var decoded = NativeAutoUnlockKeyTransfer.request(keyTransferRequest(key.record(), target), LOCAL)) {
                    assertEquals(PEER, decoded.peer());
                    assertArrayEquals(key.record(), decoded.key());
                    assertEquals(target != PEER, decoded.targetMatches());
                }
            }
            var decoded = NativeAutoUnlockKeyTransfer.request(keyTransferRequest(key.record(), LOCAL), LOCAL);
            decoded.close();
            assertArrayEquals(new byte[73], decoded.key());
        }
    }

    @Test
    public void wrapperCannotAcceptSessionProtocolExtensionsWrongSessionOrDuplicateFields() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] valid = keyTransferRequest(key.record(), LOCAL);
            byte[] wrong = valid.clone();
            wrong[4] ^= 1;
            for (byte[] wire : new byte[][]{wrong, BridgeTestBytes.concat(valid, new byte[]{32, 101}),
                    BridgeTestBytes.concat(valid, new byte[]{8, 1}), new byte[2049], new byte[0]}) {
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.request(wire, LOCAL));
            }
        }
    }

    @Test
    public void malformedKeysUnknownFieldsAndInvalidFlagsCannotBeImported() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (byte[] payload : new byte[][]{
                    new AppleKeychainWire().number(1, 2).text(2, PEER.toString()).data(3, new byte[73]).bytes(),
                    new AppleKeychainWire().number(1, 2).text(2, "other-device").data(3, key.record()).bytes(),
                    new AppleKeychainWire().number(1, 2).text(2, PEER.toString()).data(3, key.record()).number(5, 2).bytes(),
                    new AppleKeychainWire().number(1, 2).text(2, PEER.toString()).data(3, key.record()).number(9, 1).bytes()}) {
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.request(wrapKeyTransfer(payload), LOCAL));
            }
        }
    }

    @Test
    public void responseContainsOnlyOwnPublicRecordUsingInsertOnlyNativeVersion() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] response = NativeAutoUnlockKeyTransfer.response(LOCAL, key.record());
            NativeAutoUnlockKeyTransfer.requireResponse(response);
            var outer = AppleKeychainWire.fields(response);
            var inner = AppleKeychainWire.fields(AppleKeychainWire.data(outer, 3));
            try {
                assertEquals(1, AppleKeychainWire.number(inner, 1));
                assertEquals(1, AppleKeychainWire.number(inner, 3));
                assertEquals(0, AppleKeychainWire.number(inner, 4));
                var catalog = (Map<?, ?>) AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner, 2));
                assertEquals(1, catalog.size());
                assertArrayEquals(key.record(), (byte[]) catalog.get(LOCAL.toString().toUpperCase(Locale.ROOT)));
                assertTrue(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.keyReply(response)));
                assertArrayEquals(response, NativeAutoUnlockWire.keyReply(NativeAutoUnlockWire.keyReply(response)));
                assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.keyReply(response) + "\nSTOP"));
            } finally {
                IdsMessageProtectionIdentity.wipeValues(outer);
                IdsMessageProtectionIdentity.wipeValues(inner);
            }
        }
    }

    @Test
    public void responsePreservesRequestedIdentifierCase() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (String label : new String[]{LOCAL.toString(), LOCAL.toString().toUpperCase(Locale.ROOT)}) {
                byte[] wire = NativeAutoUnlockKeyTransfer.response(label, key.record());
                NativeAutoUnlockKeyTransfer.requireResponse(wire);
                var outer = AppleKeychainWire.fields(wire);
                var inner = AppleKeychainWire.fields(AppleKeychainWire.data(outer, 3));
                try {
                    assertTrue(((Map<?, ?>) AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner, 2))).containsKey(label));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(outer);
                    IdsMessageProtectionIdentity.wipeValues(inner);
                }
            }
        }
    }

    @Test
    public void enrolledWatchRefreshReceivesOnlyThePersistedLocalPublicRecord() {
        try (var local = NativeAutoUnlockLocalKey.generate(new SecureRandom());
             var peer = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (UUID target : new UUID[]{null, LOCAL}) {
                byte[] wire = NativeAutoUnlockKeyTransfer.responseToRequest(keyTransferRequest(peer.record(), target), LOCAL, PEER, peer.record(), local.record());
                NativeAutoUnlockKeyTransfer.requireResponse(wire);
                var outer = AppleKeychainWire.fields(wire);
                var inner = AppleKeychainWire.fields(AppleKeychainWire.data(outer, 3));
                try {
                    var catalog = (Map<?, ?>) AppleBinaryPropertyList.decode(AppleKeychainWire.data(inner, 2));
                    String label = target == null ? LOCAL.toString().toUpperCase(Locale.ROOT) : LOCAL.toString();
                    assertEquals(1, catalog.size());
                    assertArrayEquals(local.record(), (byte[]) catalog.get(label));
                    IdsMessageProtectionIdentity.wipeValues(catalog);
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(outer);
                    IdsMessageProtectionIdentity.wipeValues(inner);
                }
            }
        }
    }

    @Test
    public void refreshCannotChangeThePeerIdentityOrAnswerForAnotherTarget() {
        try (var local = NativeAutoUnlockLocalKey.generate(new SecureRandom());
             var peer = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            byte[] valid = keyTransferRequest(peer.record(), LOCAL);
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.responseToRequest(valid, LOCAL, LOCAL, peer.record(), local.record()));
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.responseToRequest(valid, LOCAL, PEER, local.record(), local.record()));
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.responseToRequest(valid, LOCAL, PEER, null, local.record()));
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.responseToRequest(keyTransferRequest(peer.record(), PEER), LOCAL, PEER, peer.record(), local.record()));
        }
    }

    @Test
    public void responseRejectsReplacingCatalogsMultipleDevicesOrPrivateSeed() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (Map<String, byte[]> catalog : List.of(Map.of(LOCAL.toString(), key.record(), PEER.toString(), key.record()), Map.of(LOCAL.toString(), key.seed()))) {
                byte[] payload = new AppleKeychainWire().number(1, 1).data(2, AppleBinaryPropertyList.encode(catalog)).number(3, 1).number(4, 0).number(5, 0).bytes();
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.requireResponse(wrapKeyTransfer(payload)));
            }
            byte[] payload = new AppleKeychainWire().number(1, 2).data(2, AppleBinaryPropertyList.encode(Map.of(LOCAL.toString(), key.record())))
                    .number(3, 1).number(4, 0).number(5, 0).bytes();
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.requireResponse(wrapKeyTransfer(payload)));
        }
    }

    // --- NativeAutoUnlockAuthenticationExchangeTest ---

    private final UUID authSession = UUID.randomUUID();
    private final Map<String, byte[]> authVector = SyntheticUnlockFixtures.authentication();
    private final byte[] authTransport = SyntheticUnlockFixtures.randomBytes(64);
    private final byte[] authNonce = SyntheticUnlockFixtures.randomBytes(12);

    private byte[] authBytes(String name) {
        return authVector.get(name).clone();
    }

    private NativeAutoUnlockAuthenticationExchange authExchange() {
        return authExchange(authBytes("previousSecret"));
    }

    private NativeAutoUnlockAuthenticationExchange authExchange(byte[] storedSecret) {
        return authExchange(storedSecret, null);
    }

    private NativeAutoUnlockAuthenticationExchange authExchange(byte[] storedSecret, byte[] previousSecret) {
        return new NativeAutoUnlockAuthenticationExchange(authSession, authBytes("signingSeed"), authBytes("peerRecord"),
                storedSecret, previousSecret, authTransport, new SecureRandom() {
            private int count;

            @Override
            public void nextBytes(byte[] data) {
                if (data.length == 12) {
                    System.arraycopy(authNonce, 0, data, 0, data.length);
                    return;
                }
                byte[] value = authBytes(count++ == 0 ? "ephemeralPrivate" : "secret");
                assertEquals(value.length, data.length);
                System.arraycopy(value, 0, data, 0, data.length);
            }
        });
    }

    private byte[] authFrame(UUID id, int type, byte[] body) {
        byte[] wire = NativeAutoUnlockBluetoothEnvelope.seal(id, type, body, authTransport, new SecureRandom());
        byte[] data = new byte[wire.length + 1];
        data[0] = 7;
        System.arraycopy(wire, 0, data, 1, wire.length);
        return data;
    }

    private byte[] authInitial() {
        return authFrame(authSession, 301, new AppleKeychainWire().number(1, 3).data(4, authBytes("firstPacket")).bytes());
    }

    private byte[] authLast() {
        return authFrame(authSession, 9, new AppleKeychainWire().number(1, 2).data(3, authBytes("finalPacket")).bytes());
    }

    @Test
    public void lostConfirmationFallbackStillRequiresTheFreshNativeSignatureAndSecret() {
        byte[] newer = authBytes("secret");
        try (var exchange = authExchange(newer, authBytes("previousSecret"))) {
            exchange.response(authInitial());
            byte[][] old = {null};
            byte[][] next = {null};
            byte[][] borrowed = {null};
            var proof = exchange.finish(authLast(), key -> { }, (previous, replacement) -> {
                old[0] = previous.clone();
                next[0] = replacement.clone();
                borrowed[0] = replacement;
            });
            assertTrue(proof.peerSignatureVerified());
            assertArrayEquals(authBytes("previousSecret"), old[0]);
            assertArrayEquals(authBytes("secret"), next[0]);
            assertArrayEquals(new byte[32], borrowed[0]);
        }
        byte[] wrong = authBytes("previousSecret");
        wrong[0] ^= 1;
        int[] calls = {0};
        try (var exchange = authExchange(newer, wrong)) {
            exchange.response(authInitial());
            assertThrows(IllegalArgumentException.class,
                    () -> exchange.finish(authLast(), key -> { }, (previous, replacement) -> calls[0]++));
            assertEquals(0, calls[0]);
        }
    }

    @Test
    public void nativeRejectionNeverReleasesASecretUpdate() {
        int[] calls = {0};
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            var proof = exchange.finish(authFrame(authSession, 9, new AppleKeychainWire().number(1, 2).number(4, 215).bytes()),
                    key -> { }, (previous, replacement) -> calls[0]++);
            assertFalse(proof.peerSignatureVerified());
            assertEquals(0, calls[0]);
        }
    }

    @Test
    public void responseUsesTheNativeV2Type8AndMatchesTheSyntheticTranscript() {
        try (var exchange = authExchange()) {
            byte[] nearby = exchange.response(authInitial());
            try (var message = NativeAutoUnlockBluetoothEnvelope.open(Arrays.copyOfRange(nearby, 1, nearby.length), authSession, authTransport)) {
                assertEquals(8, message.type());
                var fields = AppleKeychainWire.fields(message.payload());
                try {
                    assertEquals(Set.of(1, 3), fields.keySet());
                    assertEquals(2, AppleKeychainWire.number(fields, 1));
                    assertArrayEquals(authBytes("response"), AppleKeychainWire.data(fields, 3));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(fields);
                }
            }
            var proof = exchange.finish(authLast());
            assertTrue(proof.peerSignatureVerified());
            assertEquals(0, proof.nativeError());
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(authLast()));
            assertThrows(IllegalArgumentException.class, () -> exchange.response(authInitial()));
        }
    }

    @Test
    public void outerSessionTamperingAndUnauthenticatedRepliesCannotAdvanceTheExchange() {
        for (byte[] invalid : new byte[][]{new byte[]{7, 8, 1}, authFrame(UUID.randomUUID(), 301,
                new AppleKeychainWire().number(1, 3).data(4, authBytes("firstPacket")).bytes()),
                authFrame(authSession, 9, new AppleKeychainWire().number(1, 2).data(3, authBytes("firstPacket")).bytes()),
                authFrame(authSession, 301, new AppleKeychainWire().number(1, 4).data(4, authBytes("firstPacket")).bytes())}) {
            try (var exchange = authExchange()) {
                assertThrows(IllegalArgumentException.class, () -> exchange.response(invalid));
                assertThrows(IllegalArgumentException.class, () -> exchange.response(authInitial()));
            }
        }
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            byte[] altered = authLast();
            altered[altered.length - 2] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(altered));
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(authLast()));
        }
    }

    @Test
    public void nativeErrorsAndWrongSavedSecretCannotBecomeProofs() {
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            var proof = exchange.finish(authFrame(authSession, 9, new AppleKeychainWire().number(1, 2).number(4, 215).bytes()));
            assertFalse(proof.peerSignatureVerified());
            assertEquals(215, proof.nativeError());
        }
        byte[] wrong = authBytes("previousSecret");
        wrong[0] ^= 1;
        try (var exchange = authExchange(wrong)) {
            exchange.response(authInitial());
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(authLast()));
        }
    }

    @Test
    public void onlyVerifiedFinalProofDeliversTheNativePerAttemptRadioKeyAndWipesItsBorrowedView() {
        byte[][] borrowed = {null};
        byte[][] copied = {null};
        int[] calls = {0};
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            var proof = exchange.finish(authLast(), key -> {
                calls[0]++;
                borrowed[0] = key;
                copied[0] = key.clone();
            });
            assertTrue(proof.peerSignatureVerified());
            assertEquals(1, calls[0]);
            assertArrayEquals(authBytes("sessionToken"), copied[0]);
            assertArrayEquals(new byte[64], borrowed[0]);
            assertFalse(Arrays.equals(authTransport, copied[0]));
        }
        calls[0] = 0;
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            var proof = exchange.finish(authFrame(authSession, 9, new AppleKeychainWire().number(1, 2).number(4, 215).bytes()), key -> calls[0]++);
            assertFalse(proof.peerSignatureVerified());
            assertEquals(0, calls[0]);
        }
        byte[] wrong = authBytes("previousSecret");
        wrong[0] ^= 1;
        try (var exchange = authExchange(wrong)) {
            exchange.response(authInitial());
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(authLast(), key -> calls[0]++));
            assertEquals(0, calls[0]);
        }
    }

    @Test
    public void failingRadioConsumerStillWipesTheEphemeralKeyAndConsumesTheAuthentication() {
        byte[][] borrowed = {null};
        try (var exchange = authExchange()) {
            exchange.response(authInitial());
            assertThrows(IllegalStateException.class, () -> exchange.finish(authLast(), key -> {
                borrowed[0] = key;
                throw new IllegalStateException();
            }));
            assertArrayEquals(new byte[64], borrowed[0]);
            assertThrows(IllegalArgumentException.class, () -> exchange.finish(authLast()));
        }
    }
}
