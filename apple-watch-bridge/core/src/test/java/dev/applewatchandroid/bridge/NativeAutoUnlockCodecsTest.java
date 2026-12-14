package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.junit.Test;

public final class NativeAutoUnlockCodecsTest {

    // --- NativeAutoUnlockLocalKeyTest ---

    @Test
    public void persistedKeyRestoresSameSigningIdentityAndPublicRecord() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom());
             var restored = NativeAutoUnlockLocalKey.decode(key.encode())) {
            assertArrayEquals(key.seed(), restored.seed());
            assertArrayEquals(key.record(), restored.record());
            assertEquals(10, key.record()[38]);
            assertEquals(73, key.record().length);
            assertEquals(106, key.encode().length);
        }
    }

    @Test
    public void corruptedSeedRecordVersionAndLengthAreRejected() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            for (int offset : new int[]{0, 1, 35, 74}) {
                byte[] bytes = key.encode();
                bytes[offset] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockLocalKey.decode(bytes));
            }
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockLocalKey.decode(new byte[105]));
        }
    }

    @Test
    public void callerCannotMutateStoredKeyAndCloseRemovesAccess() {
        var key = NativeAutoUnlockLocalKey.generate(new SecureRandom());
        byte[] expected = key.record();
        BridgeTestBytes.wipeAll(key.record(), key.encode());
        assertArrayEquals(expected, key.record());
        key.close();
        key.close();
        assertThrows(IllegalStateException.class, key::seed);
        assertThrows(IllegalStateException.class, key::encode);
    }

    // --- NativeAutoUnlockCompletionTest ---

    private final UUID completionSession = UUID.randomUUID();
    private final byte[] zeroToken = new byte[64];

    private byte[] ack(UUID id, int type, byte[] payload) {
        byte[] wire = NativeAutoUnlockBluetoothEnvelope.seal(id, type, payload, zeroToken, new SecureRandom());
        byte[] frame = new byte[wire.length + 1];
        frame[0] = 7;
        System.arraycopy(wire, 0, frame, 1, wire.length);
        return frame;
    }

    @Test
    public void nativePhoneRelockArrivesOnContinuityAuthRatherThanKeyCatalog() {
        assertTrue(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC, 110, false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativeAutoUnlockWire.KEY_TOPIC, 110, false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC, 4, false));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(NativePairedUnlockStatus.TOPIC, 110, true));
        assertFalse(NativeAutoUnlockCompletion.relockRoute(null, 110, false));
    }

    @Test
    public void usesNativeType10AndTheWatchConfirmationFieldNumbers() {
        byte[] frame = NativeAutoUnlockCompletion.confirmation(completionSession, zeroToken, new SecureRandom());
        try (var message = NativeAutoUnlockBluetoothEnvelope.open(Arrays.copyOfRange(frame, 1, frame.length), completionSession, zeroToken)) {
            assertEquals(10, message.type());
            assertArrayEquals(new byte[]{8, 1, 24, 1, 32, 1, 40, 0}, message.payload());
        }
    }

    @Test
    public void onlyAnAuthenticatedSuccessfulAckForThisSessionConfirmsDelivery() {
        assertTrue(NativeAutoUnlockCompletion.acknowledgement(ack(completionSession, 11, new byte[]{8, 1, 16, 1}), completionSession, zeroToken));
        assertFalse(NativeAutoUnlockCompletion.acknowledgement(ack(completionSession, 11, new byte[]{8, 1, 16, 0}), completionSession, zeroToken));
        for (byte[] frame : new byte[][]{ack(UUID.randomUUID(), 11, new byte[]{8, 1, 16, 1}), ack(completionSession, 9, new byte[]{8, 1, 16, 1}),
                ack(completionSession, 11, new byte[]{8, 1, 16, 1, 24, 1}), ack(completionSession, 11, new byte[]{8, 1, 16, 1, 16, 1})}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockCompletion.acknowledgement(frame, completionSession, zeroToken));
        }
        byte[] changed = ack(completionSession, 11, new byte[]{8, 1, 16, 1});
        changed[changed.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockCompletion.acknowledgement(changed, completionSession, zeroToken));
    }

    @Test
    public void relockRequiresTheNativeVersionOneBody() {
        assertTrue(NativeAutoUnlockCompletion.relock(new byte[]{8, 1}));
        assertFalse(NativeAutoUnlockCompletion.relock(new byte[]{8, 1, 8, 1}));
        assertFalse(NativeAutoUnlockCompletion.relock(new byte[]{8, 2}));
        assertFalse(NativeAutoUnlockCompletion.relock(null));
    }

    // --- NativeAutoUnlockDiagnosticReplyTest ---

    private final UUID diagSession = UUID.randomUUID();

    private static byte[] nearby(byte[] data) {
        byte[] wire = new byte[data.length + 1];
        wire[0] = 7;
        System.arraycopy(data, 0, wire, 1, data.length);
        return wire;
    }

    private static byte[] diagError(byte[] payload) {
        return nearby(new AppleKeychainWire().number(1, 1).data(3, payload).number(4, 309).bytes());
    }

    @Test
    public void authenticatesTheEnvelopeAndReportsOnlyNativeMetadata() {
        byte[] payload = new AppleKeychainWire().number(1, 4).data(4, new byte[36]).bytes();
        byte[] wire = nearby(NativeAutoUnlockBluetoothEnvelope.seal(diagSession, 302, payload, zeroToken, new SecureRandom()));
        var metadata = NativeAutoUnlockDiagnosticReply.inspect(wire, diagSession, zeroToken);
        assertTrue(metadata.envelopeAuthenticated());
        assertEquals(302, metadata.type());
        assertEquals(4, metadata.version());
        assertEquals(36, metadata.keyBytes());
        assertEquals(-1, metadata.error());
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockDiagnosticReply.inspect(wire, UUID.randomUUID(), zeroToken));
    }

    @Test
    public void nativeClearDecryptionErrorIsNeverAnAuthenticatedReply() {
        byte[] wire = diagError(new AppleKeychainWire().number(1, 1).number(2, 120).bytes());
        var metadata = NativeAutoUnlockDiagnosticReply.inspect(wire, diagSession, zeroToken);
        assertFalse(metadata.envelopeAuthenticated());
        assertEquals(309, metadata.type());
        assertEquals(120, metadata.error());
        // Unbound error diagnostics are deliberately distinguishable from an exact-session cryptographic proof.
        assertFalse(NativeAutoUnlockDiagnosticReply.inspect(wire, UUID.randomUUID(), zeroToken).envelopeAuthenticated());
    }

    @Test
    public void watchInitialReplyUsesType301ForBothKeyDataAndNativeRejection() {
        byte[] rejected = nearby(NativeAutoUnlockBluetoothEnvelope.seal(diagSession, 301,
                new AppleKeychainWire().number(1, 4).number(5, 114).bytes(), zeroToken, new SecureRandom()));
        var error = NativeAutoUnlockDiagnosticReply.inspect(rejected, diagSession, zeroToken);
        assertTrue(error.envelopeAuthenticated());
        assertEquals(301, error.type());
        assertEquals(114, error.error());
        assertEquals(-1, error.keyBytes());
        byte[] accepted = nearby(NativeAutoUnlockBluetoothEnvelope.seal(diagSession, 301,
                new AppleKeychainWire().number(1, 4).data(4, new byte[36]).bytes(), zeroToken, new SecureRandom()));
        var key = NativeAutoUnlockDiagnosticReply.inspect(accepted, diagSession, zeroToken);
        assertEquals(36, key.keyBytes());
        assertEquals(-1, key.error());
    }

    @Test
    public void noPlainAuthenticationFallbackForTamperedCiphertextOrMalformedErrors() {
        byte[] wire = nearby(NativeAutoUnlockBluetoothEnvelope.seal(diagSession, 302, new byte[]{8, 4}, zeroToken, new SecureRandom()));
        wire[8] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockDiagnosticReply.inspect(wire, diagSession, zeroToken));
        for (byte[] invalid : new byte[][]{
                nearby(NativeAutoUnlockEnvelope.encode(diagSession, 302, new byte[]{8, 4})),
                diagError(new AppleKeychainWire().number(1, 1).number(2, 120).number(2, 120).bytes()),
                diagError(new AppleKeychainWire().number(1, 1).number(2, 65536).bytes()),
                diagError(new AppleKeychainWire().number(1, 2).number(2, 120).bytes()),
                new byte[]{2, 1}, new byte[4097]}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockDiagnosticReply.inspect(invalid, diagSession, zeroToken));
        }
    }

    // --- NativeAutoUnlockBluetoothEnvelopeTest ---

    private final UUID btSession = UUID.randomUUID();
    private final byte[] btToken = SyntheticUnlockFixtures.randomBytes(64);
    private final byte[] btNonce = SyntheticUnlockFixtures.randomBytes(12);
    private final byte[] btPlaintext = SyntheticUnlockFixtures.envelope(btSession, 12, new byte[]{8, 1});
    private final byte[] btExpectedWire = SyntheticUnlockFixtures.bluetoothWire(btPlaintext, btToken, btNonce);

    private SecureRandom fixedBtNonce() {
        return SyntheticUnlockFixtures.fixedRandom(btNonce);
    }

    @Test
    public void matchesNativeSha512HkdfAndChaCha20Poly1305Exactly() {
        byte[] wire = NativeAutoUnlockBluetoothEnvelope.seal(btSession, 12, new byte[]{8, 1}, btToken, fixedBtNonce());
        assertArrayEquals(btExpectedWire, wire);
        try (var message = NativeAutoUnlockBluetoothEnvelope.open(wire, btSession, btToken)) {
            assertEquals(12, message.type());
            assertArrayEquals(new byte[]{8, 1}, message.payload());
        }
        assertArrayEquals(btPlaintext, NativeAutoUnlockEnvelope.encode(btSession, 12, new byte[]{8, 1}));
    }

    @Test
    public void alteredNonceTagOrCiphertextCannotExposeAPlaintextMessage() {
        for (int field : new int[]{9, 10, 11}) {
            var fields = AppleKeychainWire.fields(btExpectedWire);
            AppleKeychainWire.data(fields, field)[0] ^= 1;
            byte[] wire = new AppleKeychainWire().number(1, 2).data(9, AppleKeychainWire.data(fields, 9))
                    .data(10, AppleKeychainWire.data(fields, 10)).data(11, AppleKeychainWire.data(fields, 11)).bytes();
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.open(wire, btSession, btToken));
        }
    }

    @Test
    public void anotherPairOrSessionCannotReadTheEnvelope() {
        byte[] key = btToken.clone();
        key[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.open(btExpectedWire, btSession, key));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.open(btExpectedWire, UUID.randomUUID(), btToken));
    }

    @Test
    public void rejectsPlaintextDuplicateFieldsUnknownVariantsAndInvalidBounds() {
        byte[] wire = btExpectedWire;
        byte[] wrongVersion = wire.clone();
        wrongVersion[1] = 1;
        for (byte[] rejected : new byte[][]{btPlaintext, new byte[0], new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 129],
                wrongVersion, BridgeTestBytes.concat(wire, new byte[]{8, 1}), BridgeTestBytes.concat(wire, new byte[]{0x30, 1}), Arrays.copyOf(wire, wire.length - 1)}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.open(rejected, btSession, btToken));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.seal(btSession, 12, new byte[0], new byte[63], fixedBtNonce()));
    }

    @Test
    public void framesUseTheNativeTypeAnd24BitLengthWithBoundedPayloads() {
        byte[] wire = btExpectedWire;
        byte[] frame = NativeAutoUnlockBluetoothEnvelope.frame(wire);
        assertEquals(3, frame[0]);
        assertEquals(wire.length, ((frame[1] & 255) << 16) | ((frame[2] & 255) << 8) | (frame[3] & 255));
        assertArrayEquals(wire, Arrays.copyOfRange(frame, 4, frame.length));
        byte[] large = NativeAutoUnlockBluetoothEnvelope.frame(new byte[65536]);
        assertEquals(1, large[1]);
        assertEquals(0, large[2]);
        assertEquals(0, large[3]);
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.frame(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockBluetoothEnvelope.frame(new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 129]));
    }

    // --- NativeAutoUnlockCredentialsTest ---

    private static final UUID CRED_SESSION = UUID.fromString("00112233-4455-4677-8899-aabbccddeeff");
    private final byte[] credLocal;
    private final byte[] credPeer;

    public NativeAutoUnlockCodecsTest() {
        try (var a = NativeAutoUnlockLocalKey.generate(new SecureRandom());
             var b = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            credLocal = a.record();
            credPeer = b.record();
        }
    }

    private Map<String, Object> credValues() throws Exception {
        var values = new LinkedHashMap<String, Object>();
        values.put("version", 1L);
        values.put("state", "PAIRED");
        values.put("session", CRED_SESSION.toString());
        values.put("peerRecord", credPeer.clone());
        values.put("secret", new byte[32]);
        values.put("localKeyHash", MessageDigest.getInstance("SHA-256").digest(credLocal));
        values.put("rangingToken", new byte[64]);
        return values;
    }

    private NativeAutoUnlockCredentials readCreds(Map<String, Object> values) {
        return NativeAutoUnlockCredentials.decode(AppleBinaryPropertyList.encode(values), credLocal);
    }

    @Test
    public void readsCompletedEnrollmentWithoutReturningMutableInternalState() throws Exception {
        try (var saved = readCreds(credValues())) {
            assertEquals(CRED_SESSION, saved.session());
            assertArrayEquals(credPeer, saved.peerRecord());
            byte[] secret = saved.secret();
            byte[] ranging = saved.rangingToken();
            byte[] key = saved.peerRecord();
            secret[0] = 1;
            ranging[0] = 1;
            key[0] = 1;
            assertArrayEquals(new byte[32], saved.secret());
            assertArrayEquals(new byte[64], saved.rangingToken());
            assertArrayEquals(credPeer, saved.peerRecord());
            assertEquals("NativeAutoUnlockCredentials[valuesRedacted=true]", saved.toString());
        }
    }

    @Test
    public void pendingOrPartialMaterialIsNeverTreatedAsAnEnrollment() throws Exception {
        var pending = credValues();
        pending.put("state", "PENDING");
        pending.remove("rangingToken");
        assertThrows(IllegalArgumentException.class, () -> readCreds(pending));
        for (String field : credValues().keySet()) {
            var partial = credValues();
            partial.remove(field);
            assertThrows(IllegalArgumentException.class, () -> readCreds(partial));
        }
    }

    @Test
    public void enrollmentIsBoundToThePersistedLocalSigningRecord() throws Exception {
        byte[] bytes = AppleBinaryPropertyList.encode(credValues());
        try (var other = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockCredentials.decode(bytes, other.record()));
        }
        var reflected = credValues();
        reflected.put("peerRecord", credLocal.clone());
        assertThrows(IllegalArgumentException.class, () -> readCreds(reflected));
    }

    @Test
    public void rejectsWrongShapesVersionsAndSessionIdentifiers() throws Exception {
        for (var invalid : Map.<String, Object>of("version", 2L, "state", "PENDING", "session", "not-a-uuid",
                "secret", new byte[31], "rangingToken", new byte[63], "localKeyHash", new byte[31], "peerRecord", new byte[73]).entrySet()) {
            var values = credValues();
            values.put(invalid.getKey(), invalid.getValue());
            assertThrows(IllegalArgumentException.class, () -> readCreds(values));
        }
        for (String id : new String[]{"00000000-0000-0000-0000-000000000000", "112233-4455-4677-8899-aabbccddeeff"}) {
            var values = credValues();
            values.put("session", id);
            assertThrows(IllegalArgumentException.class, () -> readCreds(values));
        }
        var extra = credValues();
        extra.put("authorizationAvailable", true);
        assertThrows(IllegalArgumentException.class, () -> readCreds(extra));
    }

    @Test
    public void boundsUntrustedInputAndErasesClosedCredentials() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockCredentials.decode(new byte[4097], credLocal));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockCredentials.decode(new byte[0], credLocal));
        var saved = readCreds(credValues());
        saved.close();
        saved.close();
        assertThrows(IllegalArgumentException.class, saved::secret);
        assertThrows(IllegalArgumentException.class, saved::rangingToken);
        assertThrows(IllegalArgumentException.class, saved::peerRecord);
        assertThrows(IllegalArgumentException.class, saved::session);
    }

    // --- NativeAutoUnlockEnvelopeTest ---

    // 21S71 SDAutoUnlockPairingSession.wrapPayload:withType: + SDAutoUnlockSessionWrapper.writeTo:.
    private static final byte[] ENVELOPE_VECTOR = BridgeTestBytes.hex("0801121000112233445546778899aabbccddeeff1a0208012065");

    @Test
    public void nativeDirectIdsFieldLayoutAndUuidByteOrder() {
        assertEquals(2001, NativeAutoUnlockEnvelope.PROTOBUF_TYPE);
        assertArrayEquals(ENVELOPE_VECTOR, NativeAutoUnlockEnvelope.encode(CRED_SESSION, 101, new byte[]{8, 1}));
        try (var message = NativeAutoUnlockEnvelope.decode(ENVELOPE_VECTOR, CRED_SESSION)) {
            assertEquals(101, message.type());
            assertArrayEquals(new byte[]{8, 1}, message.payload());
            assertFalse(message.toString().contains(CRED_SESSION.toString()));
        }
    }

    @Test
    public void reorderedFieldsStillRequireTheExactOutstandingSession() {
        byte[] reordered = BridgeTestBytes.hex("20651a020801121000112233445546778899aabbccddeeff0801");
        try (var message = NativeAutoUnlockEnvelope.decode(reordered, CRED_SESSION)) {
            assertEquals(101, message.type());
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(reordered, UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(reordered, null));
    }

    @Test
    public void missingDuplicateWrongVersionAndTruncatedFieldsAreRejected() {
        for (byte[] bytes : new byte[][]{null, {}, Arrays.copyOf(ENVELOPE_VECTOR, ENVELOPE_VECTOR.length - 1),
                Arrays.copyOfRange(ENVELOPE_VECTOR, 2, ENVELOPE_VECTOR.length),
                BridgeTestBytes.concat(ENVELOPE_VECTOR, new byte[]{8, 1}), BridgeTestBytes.concat(ENVELOPE_VECTOR, new byte[]{18, 0}),
                BridgeTestBytes.concat(ENVELOPE_VECTOR, new byte[]{26, 0}), BridgeTestBytes.concat(ENVELOPE_VECTOR, new byte[]{32, 101})}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(bytes, CRED_SESSION));
        }
        byte[] wrongVersion = ENVELOPE_VECTOR.clone();
        wrongVersion[1] = 2;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(wrongVersion, CRED_SESSION));
        byte[] shortUuid = ENVELOPE_VECTOR.clone();
        shortUuid[3] = 15;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(shortUuid, CRED_SESSION));
    }

    @Test
    public void proxyAndBleCryptoVariantsCannotMasqueradeAsDirectIds() {
        for (byte[] extension : new byte[][]{{42, 16, 0}, {48, 0}, {48, 1}, {56, 1}, {64, 1},
                {74, 0}, {82, 0}, {90, 0}, {96, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(BridgeTestBytes.concat(ENVELOPE_VECTOR, extension), CRED_SESSION));
        }
    }

    @Test
    public void nonCanonicalOverflowAndOversizedInputsAreRejected() {
        for (byte[] bytes : new byte[][]{
                BridgeTestBytes.concat(new byte[]{8, (byte) 129, 0}, Arrays.copyOfRange(ENVELOPE_VECTOR, 2, ENVELOPE_VECTOR.length)),
                BridgeTestBytes.concat(ENVELOPE_VECTOR, new byte[]{(byte) 128, (byte) 128, (byte) 128, (byte) 128, 16}),
                BridgeTestBytes.concat(Arrays.copyOf(ENVELOPE_VECTOR, 21), new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255, 15}),
                new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 65]}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(bytes, CRED_SESSION));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(new UUID(0, 0), 101, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(CRED_SESSION, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.encode(CRED_SESSION, 101, new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 1]));
    }

    @Test
    public void boundedPayloadIsIsolatedAndDestroyed() {
        byte[] payload = BridgeTestBytes.repeated(7, NativeAutoUnlockEnvelope.MAX_PAYLOAD);
        byte[] encoded = NativeAutoUnlockEnvelope.encode(CRED_SESSION, 105, payload);
        var message = NativeAutoUnlockEnvelope.decode(encoded, CRED_SESSION);
        BridgeTestBytes.wipe(encoded);
        byte[] copy = message.payload();
        copy[0] = 0;
        assertEquals(7, message.payload()[0]);
        message.close();
        message.close();
        assertThrows(IllegalStateException.class, message::payload);
    }

    // --- NativeAutoUnlockInitialRequestTest ---

    private final SyntheticUnlockFixtures.Nearby initialFixture = SyntheticUnlockFixtures.nearby(4);

    private SecureRandom initialNonce() {
        return SyntheticUnlockFixtures.fixedRandom(initialFixture.nonce());
    }

    @Test
    public void matchesIndependentV4SenderTimestampAndEncryptionVector() {
        UUID session = initialFixture.session();
        UUID sender = initialFixture.sender();
        assertArrayEquals(initialFixture.payload(), NativeAutoUnlockInitialRequest.payload(SyntheticUnlockFixtures.CREDENTIAL_TIME));
        byte[] nearby = NativeAutoUnlockInitialRequest.nearby(session, sender, SyntheticUnlockFixtures.CREDENTIAL_TIME, initialFixture.token(), initialNonce());
        assertEquals(7, nearby[0]);
        assertArrayEquals(initialFixture.wire(), Arrays.copyOfRange(nearby, 1, nearby.length));
        // Initial sender metadata must not silently weaken the strict four-field response decoder.
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockEnvelope.decode(initialFixture.plaintext(), session));
    }

    @Test
    public void rejectsMissingSenderBadTokenAndInvalidCredentialDate() {
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.nearby(id, null, 978307200000L, initialFixture.token(), initialNonce()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.nearby(id, id, 978307200000L, new byte[63], initialNonce()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.payload(0));
    }

    @Test
    public void radioDiagnosticIdentifiesActualPeerWithoutInventingChannelsOrRelaxingPolicy() {
        byte[] address = {2, 3, 4, 5, 6, 7};
        // Independently encoded protobuf: only the real address is added to the v3 fixture.
        assertArrayEquals(BridgeTestBytes.hex("080312080a060203040506071800300049000000000000000050005800"),
                NativeAutoUnlockInitialRequest.automaticRadioPayload(978307200000L, address));
        assertArrayEquals(new byte[]{2, 3, 4, 5, 6, 7}, address);
        for (byte[] bad : new byte[][]{null, new byte[5], new byte[6], new byte[]{3, 3, 4, 5, 6, 7}}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticRadioPayload(978307200000L, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticRadioPayload(0, address));
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticRadioNearby(id, null, 978307200000L, initialFixture.token(), address, initialNonce()));
    }

    @Test
    public void automaticCompatibilityUsesNativeV3WithoutApprovalOrInventedRanging() {
        var automatic = SyntheticUnlockFixtures.nearby(3);
        byte[] payload = NativeAutoUnlockInitialRequest.automaticCompatibilityPayload(SyntheticUnlockFixtures.CREDENTIAL_TIME);
        assertArrayEquals(automatic.payload(), payload);
        var fields = AppleKeychainWire.fields(payload);
        try {
            assertEquals(Set.of(1, 2, 3, 6, 9, 10, 11), fields.keySet());
            assertEquals(3, AppleKeychainWire.number(fields, 1));
            assertEquals(0, AppleKeychainWire.data(fields, 2).length);
            for (int flag : new int[]{3, 6, 10, 11}) {
                assertEquals(0, AppleKeychainWire.number(fields, flag));
            }
            assertFalse(fields.containsKey(8)); // No approval app-name field.
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
        UUID session = automatic.session();
        UUID sender = automatic.sender();
        byte[] nearby = NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(session, sender, SyntheticUnlockFixtures.CREDENTIAL_TIME, automatic.token(),
                SyntheticUnlockFixtures.fixedRandom(automatic.nonce()));
        assertEquals(7, nearby[0]);
        assertArrayEquals(automatic.wire(), Arrays.copyOfRange(nearby, 1, nearby.length));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(
                session, null, 978307200000L, initialFixture.token(), initialNonce()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticCompatibilityNearby(
                session, sender, 978307200000L, new byte[63], initialNonce()));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticCompatibilityPayload(0));
    }

    @Test
    public void actualNativeAwdlIsForwardedWithoutLosingDiscoveryOrChangingUnlockPolicy() {
        byte[] descriptor = BridgeTestBytes.hex("0a06020304050607107b189501209d01280732020102");
        byte[] original = descriptor.clone();
        byte[] payload = NativeAutoUnlockInitialRequest.automaticAwdlPayload(978307200000L, descriptor);
        var fields = AppleKeychainWire.fields(payload);
        try {
            assertArrayEquals(descriptor, AppleKeychainWire.data(fields, 2));
            assertEquals(3, AppleKeychainWire.number(fields, 1));
            for (int flag : new int[]{3, 6, 10, 11}) {
                assertEquals(0, AppleKeychainWire.number(fields, flag));
            }
            assertFalse(fields.containsKey(8));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(fields);
        }
        assertArrayEquals(original, descriptor);
        UUID id = UUID.randomUUID();
        byte[] sealed = NativeAutoUnlockInitialRequest.automaticAwdlNearby(id, id, 978307200000L, initialFixture.token(), descriptor, initialNonce());
        assertEquals(7, sealed[0]);
        assertTrue(sealed.length > payload.length);
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticAwdlPayload(0, descriptor));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticAwdlPayload(978307200000L, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockInitialRequest.automaticAwdlNearby(id, null, 978307200000L, initialFixture.token(), descriptor, initialNonce()));
    }

    // --- NativeAutoUnlockWireTest ---

    @Test
    public void attestedSetupUsesOnlyNativeVersionTwoAndPersistedPublicKey() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            UUID session = UUID.randomUUID();
            String command = NativeAutoUnlockWire.attestedPreflightCommand(key.record());
            assertFalse(OperationalCommandPolicy.isAllowed(command));
            assertTrue(NativeAutoUnlockWire.isPreflight(command));
            byte[] wire = NativeAutoUnlockWire.preflight(session, command);
            var outer = AppleKeychainWire.fields(wire);
            try {
                assertEquals(Set.of(1, 2, 3), outer.keySet());
                var fields = AppleKeychainWire.fields(NativeAutoUnlockKeyTransfer.sessionPayload(wire, session));
                try {
                    assertEquals(Set.of(1, 3), fields.keySet());
                    assertEquals(2, AppleKeychainWire.number(fields, 1));
                    assertArrayEquals(key.record(), AppleKeychainWire.data(fields, 3));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(fields);
                }
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyTransfer.sessionPayload(wire, UUID.randomUUID()));
            } finally {
                IdsMessageProtectionIdentity.wipeValues(outer);
            }
        }
    }

    @Test
    public void attestedSetupRejectsNonPhoneKeyClassAndMalformedCommands() {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            String command = NativeAutoUnlockWire.attestedPreflightCommand(key.record());
            byte[] changed = key.record();
            changed[38] = 9;
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockWire.attestedPreflightCommand(changed));
            for (String invalid : new String[]{command + "\nSTOP", command + "A", command.substring(0, command.length() - 1),
                    NativeAutoUnlockWire.ATTESTED_PREFLIGHT + Base64.getEncoder().encodeToString(changed),
                    NativeAutoUnlockWire.ATTESTED_PREFLIGHT + Base64.getEncoder().encodeToString(key.seed())}) {
                assertFalse(OperationalCommandPolicy.isAllowed(invalid));
            }
        }
    }

    @Test
    public void enrollmentPreflightUsesNativeHashOfPersistedPublicRecordOnly() throws Exception {
        try (var key = NativeAutoUnlockLocalKey.generate(new SecureRandom())) {
            UUID session = UUID.randomUUID();
            String command = NativeAutoUnlockWire.preflightCommand(key.record());
            assertFalse(OperationalCommandPolicy.isAllowed(command));
            try (var message = NativeAutoUnlockEnvelope.decode(NativeAutoUnlockWire.preflight(session, command), session)) {
                var fields = AppleKeychainWire.fields(message.payload());
                try {
                    assertEquals(Set.of(1, 4, 5), fields.keySet());
                    assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(key.record()), AppleKeychainWire.data(fields, 4));
                    assertEquals(1, AppleKeychainWire.number(fields, 1));
                    assertEquals(1, AppleKeychainWire.number(fields, 5));
                } finally {
                    IdsMessageProtectionIdentity.wipeValues(fields);
                }
            }
            assertFalse(OperationalCommandPolicy.isAllowed(command + "\nSTOP"));
            assertFalse(OperationalCommandPolicy.isAllowed(command.substring(0, command.length() - 1)));
            assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT_HASH + Base64.getEncoder().encodeToString(new byte[31])));
        }
    }

    @Test
    public void preflightHasOnlyNativeSetupVersionAndKeyRequest() {
        UUID session = UUID.randomUUID();
        try (var message = NativeAutoUnlockEnvelope.decode(NativeAutoUnlockWire.preflight(session), session)) {
            assertEquals(101, message.type());
            assertArrayEquals(new byte[]{8, 1, 40, 1}, message.payload());
        }
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT + ":CAEB"));
        assertFalse(OperationalCommandPolicy.isAllowed(NativeAutoUnlockWire.PREFLIGHT + "\nPING_WATCH"));
    }

    @Test
    public void nativeServiceDefinitionsKeepKeyTransferSeparateFromProtectedAuthentication() {
        var keys = IdsApplicationRoute.forTopic(NativeAutoUnlockWire.KEY_TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, keys.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, keys.idsPriority);
        var auth = IdsApplicationRoute.forTopic(NativeAutoUnlockEnvelope.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, auth.idsProtectionClass);
        assertEquals(IdsUtunConnectionName.PRIORITY_URGENT, auth.idsPriority);
    }

    @Test
    public void protectedTransportRejectsUnknownTypeAndUnboundedPayload() {
        NativeAutoUnlockWire.requirePayload(2001, NativeAutoUnlockWire.preflight(UUID.randomUUID()));
        NativeAutoUnlockWire.requirePayload(2002, NativeAutoUnlockKeyTransfer.sessionPacket(UUID.randomUUID(), new byte[]{8, 4}));
        for (int type : new int[]{0, 5, 110, 201, 202, 65535}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockWire.requirePayload(type, new byte[]{8, 1}));
        }
        for (byte[] payload : new byte[][]{null, new byte[0], new byte[NativeAutoUnlockEnvelope.MAX_PAYLOAD + 65]}) {
            for (int type : new int[]{2001, 2002}) {
                assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockWire.requirePayload(type, payload));
            }
        }
    }

    // --- NativeAutoUnlockKeyCodecTest ---

    // Synthetic software peer and a signature from an owned, disposable iOS 17 keybag.
    // Neither is associated with an account, paired Watch, or phone's system keybag.
    private static final byte[] KEY_PEER = BridgeTestBytes.hex("30470420ccad9c7c309e867af890f3c7f31e2975fe0b75cd8e2ea6f3352a5feb657e1c4002010a0420ed03a564f4e36b3d53c478030a4ae6e398aea6ce715428255dc0e21b30b17c4c");
    private static final byte[] KEY_SIGNER = BridgeTestBytes.hex("30470420506b244e99acc151ca8685b7846937a205d4e8f000c5bb474241849a2416416602010a0420822bb036413ed9623681b581131f04d8edbbc74caf735436a309383718ab2393");
    private static final byte[] KEY_SIGNED = BridgeTestBytes.hex("308189804021e7019234601bd3724ea513c3f6e67e44d07e0a11198bfee4fbd83fdfe8fd26387fd449219d74e805d04a5e1a916e7d59b9d7d5f021e3aca7288377e92a450d0420ccad9c7c309e867af890f3c7f31e2975fe0b75cd8e2ea6f3352a5feb657e1c4002010a0420ed03a564f4e36b3d53c478030a4ae6e398aea6ce715428255dc0e21b30b17c4c");

    @Test
    public void reproducesNativeDerAndVerifiesNativeSignature() {
        assertArrayEquals(KEY_PEER, NativeAutoUnlockKeyCodec.unsignedRecord(
                Arrays.copyOfRange(KEY_PEER, 4, 36), 10, Arrays.copyOfRange(KEY_PEER, 41, 73)));
        assertArrayEquals(Arrays.copyOfRange(KEY_PEER, 2, 73), NativeAutoUnlockKeyCodec.signingPayload(KEY_PEER));
        assertArrayEquals(KEY_SIGNED, NativeAutoUnlockKeyCodec.signedPeerRecord(KEY_PEER, Arrays.copyOfRange(KEY_SIGNED, 5, 69)));
        assertTrue(NativeAutoUnlockKeyCodec.verifyPeerRecord(KEY_SIGNED, KEY_PEER, KEY_SIGNER));
    }

    @Test
    public void softwareEd25519SignatureUsesTheSameNativePayload() {
        byte[] seed = BridgeTestBytes.repeated(42, 32);
        byte[] publicKey = new byte[32];
        byte[] signature = new byte[64];
        Ed25519.generatePublicKey(seed, 0, publicKey, 0);
        byte[] signer = NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, publicKey);
        byte[] body = NativeAutoUnlockKeyCodec.signingPayload(KEY_PEER);
        Ed25519.sign(seed, 0, body, 0, body.length, signature, 0);
        assertTrue(NativeAutoUnlockKeyCodec.verifyPeerRecord(
                NativeAutoUnlockKeyCodec.signedPeerRecord(KEY_PEER, signature), KEY_PEER, signer));
        // Signing the entire DER object is a different signature and must fail.
        Ed25519.sign(seed, 0, KEY_PEER, 0, KEY_PEER.length, signature, 0);
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(
                NativeAutoUnlockKeyCodec.signedPeerRecord(KEY_PEER, signature), KEY_PEER, signer));
    }

    @Test
    public void rejectsTamperingAndWrongPeerOrSigner() {
        byte[] changed = KEY_SIGNED.clone();
        changed[5] ^= 1;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(changed, KEY_PEER, KEY_SIGNER));
        changed = KEY_PEER.clone();
        changed[4] ^= 1;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(KEY_SIGNED, changed, KEY_SIGNER));
        changed = KEY_PEER.clone();
        changed[38] = 11;
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(KEY_SIGNED, changed, KEY_SIGNER));
        assertFalse(NativeAutoUnlockKeyCodec.verifyPeerRecord(KEY_SIGNED, KEY_PEER, KEY_PEER));
    }

    @Test
    public void rejectsNoncanonicalAndMalformedRecords() {
        for (int offset : new int[]{0, 1, 2, 3, 36, 37, 39, 40}) {
            byte[] changed = KEY_PEER.clone();
            changed[offset] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.signingPayload(changed));
        }
        for (byte[] bad : new byte[][]{null, new byte[0], Arrays.copyOf(KEY_PEER, 72), Arrays.copyOf(KEY_PEER, 74)}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.signingPayload(bad));
        }
        for (int offset : new int[]{0, 1, 2, 3, 4}) {
            byte[] changed = KEY_SIGNED.clone();
            changed[offset] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(changed, KEY_PEER, KEY_SIGNER));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(
                Arrays.copyOf(KEY_SIGNED, 141), KEY_PEER, KEY_SIGNER));
    }

    @Test
    public void rejectsUnsupportedClassAndInvalidEd25519Point() {
        for (int keyClass : new int[]{0, 8, 12, 255}) {
            assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(
                    new byte[32], keyClass, Arrays.copyOfRange(KEY_PEER, 41, 73)));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, new byte[32]));
        byte[] identity = new byte[32];
        identity[0] = 1;
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.unsignedRecord(new byte[32], 10, identity));
        byte[] changed = KEY_SIGNER.clone();
        Arrays.fill(changed, 41, 73, (byte) 0);
        assertThrows(IllegalArgumentException.class, () -> NativeAutoUnlockKeyCodec.verifyPeerRecord(KEY_SIGNED, KEY_PEER, changed));
    }

    @Test
    public void buffersAreIndependentAndNoInputIsModified() {
        byte[] peer = KEY_PEER.clone();
        byte[] signature = Arrays.copyOfRange(KEY_SIGNED, 5, 69);
        byte[] result = NativeAutoUnlockKeyCodec.signedPeerRecord(peer, signature);
        BridgeTestBytes.wipe(result);
        assertArrayEquals(KEY_PEER, peer);
        assertArrayEquals(Arrays.copyOfRange(KEY_SIGNED, 5, 69), signature);
        byte[] payload = NativeAutoUnlockKeyCodec.signingPayload(peer);
        BridgeTestBytes.wipe(payload);
        assertArrayEquals(KEY_PEER, peer);
    }
}
