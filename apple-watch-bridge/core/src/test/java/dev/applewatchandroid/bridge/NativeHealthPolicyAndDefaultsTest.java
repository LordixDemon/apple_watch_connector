package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class NativeHealthPolicyAndDefaultsTest {

    // --- NativeHealthDefaultsTest ---

    private static final NativeHealthReceivePolicy.Entity DEFAULTS = NativeHealthReceivePolicy.Entity.DEFAULTS;

    private static byte[] pair(double date, byte[]... values) {
        return BridgeTestBytes.concat(
                BridgeTestProto.fieldString(1, "secret-key"),
                BridgeTestProto.fieldDouble(2, date),
                BridgeTestBytes.concat(values));
    }

    private static byte[] dictionary(byte[]... pairs) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(BridgeTestBytes.concat(
                BridgeTestProto.fieldVarint(1, 1),
                BridgeTestProto.fieldString(2, "private-domain")));
        for (byte[] pair : pairs) {
            out.writeBytes(BridgeTestProto.fieldBytes(3, pair));
        }
        return out.toByteArray();
    }

    private static NativeHealthDefaults readDefaults(byte[] wire) {
        return NativeHealthDefaults.decode(DEFAULTS, "23S303", wire);
    }

    @Test
    public void doubleWinsOverAllOtherPresentFields() {
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldDouble(4, -0.0), BridgeTestProto.fieldVarint(3, 5), BridgeTestProto.fieldString(5, "s"), BridgeTestProto.fieldBytes(6, new byte[]{1}))))) {
            var entry = data.entries().get(0);
            assertEquals(NativeHealthDefaults.Kind.DOUBLE, entry.kind());
            assertEquals(Long.MIN_VALUE, Double.doubleToRawLongBits(entry.doubleValue()));
            assertNull(entry.integerValue());
            assertNull(entry.stringValue());
            assertNull(entry.bytesValue());
        }
    }

    @Test
    public void integerWinsOverStringAndBytesAndPreservesSigned64Bits() {
        try (var data = readDefaults(dictionary(pair(1, BridgeTestProto.fieldVarint(3, Long.MIN_VALUE), BridgeTestProto.fieldString(5, "s"), BridgeTestProto.fieldBytes(6, new byte[]{1}))))) {
            var entry = data.entries().get(0);
            assertEquals(NativeHealthDefaults.Kind.INTEGER, entry.kind());
            assertEquals(Long.valueOf(Long.MIN_VALUE), entry.integerValue());
            assertNull(entry.stringValue());
            assertNull(entry.bytesValue());
        }
    }

    @Test
    public void stringWinsOverBytesIncludingEmptyPresentString() {
        try (var data = readDefaults(dictionary(pair(1, BridgeTestProto.fieldString(5, ""), BridgeTestProto.fieldBytes(6, new byte[]{1}))))) {
            var entry = data.entries().get(0);
            assertEquals(NativeHealthDefaults.Kind.STRING, entry.kind());
            assertEquals("", entry.stringValue());
        }
    }

    @Test
    public void bytesAreRawAndOwnedRatherThanDecodedAsAnArchive() {
        byte[] bytes = {0, (byte) 255, 2};
        try (var data = readDefaults(dictionary(pair(1, BridgeTestProto.fieldBytes(6, bytes))))) {
            var entry = data.entries().get(0);
            assertEquals(NativeHealthDefaults.Kind.BYTES, entry.kind());
            byte[] first = entry.bytesValue();
            assertArrayEquals(bytes, first);
            first[0] = 7;
            assertArrayEquals(bytes, entry.bytesValue());
        }
    }

    @Test
    public void emptyBytesAreAValueWhileAbsentValueIsATombstone() {
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldBytes(6, new byte[0])), pair(1)))) {
            assertEquals(NativeHealthDefaults.Kind.BYTES, data.entries().get(0).kind());
            assertArrayEquals(new byte[0], data.entries().get(0).bytesValue());
            assertEquals(NativeHealthDefaults.Kind.TOMBSTONE, data.entries().get(1).kind());
        }
    }

    @Test
    public void zeroValuesArePresentAndNotDeletions() {
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldVarint(3, 0)), pair(0, BridgeTestProto.fieldDouble(4, 0))))) {
            assertEquals(Long.valueOf(0), data.entries().get(0).integerValue());
            assertEquals(Double.valueOf(0), data.entries().get(1).doubleValue());
        }
    }

    @Test
    public void categoriesAreExactlyOneAnd105WithoutTruncationOrFallback() {
        try (var data = NativeHealthDefaults.decode(NativeHealthReceivePolicy.Entity.PROTECTED_DEFAULTS, "23S303",
                BridgeTestBytes.concat(BridgeTestProto.fieldVarint(1, 105), BridgeTestProto.fieldString(2, "")))) {
            assertEquals("", data.domain());
            assertTrue(data.entries().isEmpty());
        }
        for (long category : new long[]{0, 105, 4294967297L}) {
            assertThrows(IllegalArgumentException.class,
                    () -> readDefaults(BridgeTestBytes.concat(BridgeTestProto.fieldVarint(1, category), BridgeTestProto.fieldString(2, ""))));
        }
        assertThrows(IllegalArgumentException.class, () -> readDefaults(BridgeTestProto.fieldString(2, "")));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthDefaults.decode(NativeHealthReceivePolicy.Entity.PROTECTED_DEFAULTS, "23S303", dictionary()));
    }

    @Test
    public void missingKeysAndDatesDoNotBecomeEmptyStringsOrZeroDates() {
        for (byte[] wire : new byte[][]{dictionary(BridgeTestProto.fieldDouble(2, 0)), dictionary(BridgeTestProto.fieldString(1, ""))}) {
            assertThrows(IllegalArgumentException.class, () -> readDefaults(wire));
        }
        try (var valid = readDefaults(BridgeTestBytes.concat(BridgeTestProto.fieldVarint(1, 1), BridgeTestProto.fieldString(2, ""),
                BridgeTestProto.fieldBytes(3, BridgeTestBytes.concat(BridgeTestProto.fieldString(1, ""), BridgeTestProto.fieldDouble(2, 0)))))) {
            assertEquals("", valid.domain());
            assertEquals("", valid.entries().get(0).key());
            assertEquals(0, valid.entries().get(0).date(), 0);
        }
    }

    @Test
    public void absentDomainUsesNativeEmptyNamespaceButRetainsOriginalPresence() {
        byte[] absent = BridgeTestBytes.concat(BridgeTestProto.fieldVarint(1, 1), BridgeTestProto.fieldBytes(3, pair(0, BridgeTestProto.fieldVarint(3, 1))));
        try (var data = readDefaults(absent);
             var empty = readDefaults(BridgeTestBytes.concat(BridgeTestProto.fieldVarint(1, 1), BridgeTestProto.fieldString(2, ""),
                     BridgeTestProto.fieldBytes(3, pair(0, BridgeTestProto.fieldVarint(3, 1)))))) {
            assertFalse(data.hasDomain());
            assertTrue(empty.hasDomain());
            assertEquals("", data.domain());
            assertArrayEquals(absent, data.original());
            try (var a = HealthDefaultsRecord.decode(DEFAULTS, "23S303", HealthDefaultsRecord.encode(data, data.entries().get(0)));
                 var b = HealthDefaultsRecord.decode(DEFAULTS, "23S303", HealthDefaultsRecord.encode(empty, empty.entries().get(0)))) {
                assertArrayEquals(a.key(), b.key());
            }
        }
    }

    @Test
    public void unsupportedBuildEntityUnknownFieldsAndNonfiniteDatesAreHeld() {
        assertThrows(IllegalArgumentException.class, () -> NativeHealthDefaults.decode(DEFAULTS, "24R365", dictionary()));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthDefaults.decode(NativeHealthReceivePolicy.Entity.SOURCE, "23S303", dictionary()));
        for (byte[] wire : new byte[][]{BridgeTestBytes.concat(dictionary(), BridgeTestProto.fieldVarint(5, 0)),
                dictionary(BridgeTestBytes.concat(pair(0), BridgeTestProto.fieldVarint(7, 0))),
                dictionary(pair(Double.NaN)), dictionary(pair(Double.POSITIVE_INFINITY))}) {
            assertThrows(IllegalArgumentException.class, () -> readDefaults(wire));
        }
    }

    @Test
    public void finiteNativeReferenceSecondsAreKeptWithoutUnixOrMillisecondConversion() {
        try (var data = readDefaults(dictionary(pair(-1), pair(0.125), pair(800000000.5)))) {
            assertEquals(-1, data.entries().get(0).date(), 0);
            assertEquals(.125, data.entries().get(1).date(), 0);
            assertEquals(800000000.5, data.entries().get(2).date(), 0);
        }
    }

    @Test
    public void valueDoubleBitsIncludingNonfiniteAreKeptWithoutInventedCoercion() {
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldDouble(4, Double.NaN)), pair(0, BridgeTestProto.fieldDouble(4, Double.NEGATIVE_INFINITY))))) {
            assertTrue(data.entries().get(0).doubleValue().isNaN());
            assertEquals(Double.valueOf(Double.NEGATIVE_INFINITY), data.entries().get(1).doubleValue());
        }
    }

    @Test
    public void policyTwoRetainsEqualAndNewerStoredDatesIncludingTombstones() {
        assertTrue(NativeHealthDefaults.replaces(null, 0));
        assertTrue(NativeHealthDefaults.replaces(1.0, 2));
        assertFalse(NativeHealthDefaults.replaces(2.0, 2));
        assertFalse(NativeHealthDefaults.replaces(3.0, 2));
        assertFalse(NativeHealthDefaults.replaces(-0.0, 0));
        assertTrue(NativeHealthDefaults.replaces(-2.0, -1));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthDefaults.replaces(Double.NaN, 0));
    }

    @Test
    public void duplicateKeyOrderIsRetainedSoEqualDateKeepsFirstAndNewestWins() {
        try (var data = readDefaults(dictionary(pair(2, BridgeTestProto.fieldVarint(3, 2)), pair(2, BridgeTestProto.fieldVarint(3, 3)), pair(1, BridgeTestProto.fieldVarint(3, 1)), pair(3)))) {
            Double date = null;
            NativeHealthDefaults.Entry selected = null;
            for (var entry : data.entries()) {
                if (NativeHealthDefaults.replaces(date, entry.date())) {
                    selected = entry;
                    date = entry.date();
                }
            }
            assertSame(data.entries().get(3), selected);
            assertEquals(NativeHealthDefaults.Kind.TOMBSTONE, selected.kind());
        }
    }

    @Test
    public void nativeIdentityAndDictionaryOriginalArePreservedWithoutAdoption() {
        byte[] wire = BridgeTestBytes.concat(dictionary(pair(0, BridgeTestProto.fieldVarint(3, 1))),
                BridgeTestProto.fieldBytes(4, BridgeTestBytes.concat(BridgeTestProto.fieldBytes(1, new byte[16]), BridgeTestProto.fieldBytes(2, new byte[16]), BridgeTestProto.fieldString(3, "origin"))));
        try (var data = readDefaults(wire)) {
            assertTrue(data.hasSyncIdentity());
            assertArrayEquals(wire, data.original());
            wire[0] = 0;
            assertNotEquals(0, data.original()[0]);
        }
    }

    @Test
    public void recordSelectorCannotEscapeItsDictionaryAndOwnsLifetime() {
        byte[] encoded;
        NativeHealthDefaults.Entry entry;
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldVarint(3, 8)), pair(1)))) {
            entry = data.entries().get(1);
            encoded = HealthDefaultsRecord.encode(data, entry);
            try (var other = readDefaults(dictionary(pair(0)))) {
                assertThrows(IllegalArgumentException.class, () -> HealthDefaultsRecord.encode(data, other.entries().get(0)));
            }
        }
        assertThrows(IllegalStateException.class, entry::key);
        var record = HealthDefaultsRecord.decode(DEFAULTS, "23S303", encoded);
        var selected = record.entry();
        assertEquals(NativeHealthDefaults.Kind.TOMBSTONE, selected.kind());
        record.close();
        record.close();
        assertThrows(IllegalStateException.class, record::entry);
        assertThrows(IllegalStateException.class, selected::date);
        for (int index : new int[]{-1, 2}) {
            byte[] invalid = encoded.clone();
            ByteBuffer.wrap(invalid).putInt(4, index);
            assertThrows(IllegalArgumentException.class, () -> HealthDefaultsRecord.decode(DEFAULTS, "23S303", invalid));
        }
    }

    @Test
    public void keyFramingDoesNotCollapseDomainAndKeySeparatorsOrEmptyFields() {
        assertFalse(Arrays.equals(HealthDefaultsRecord.key("a\nb", "c"), HealthDefaultsRecord.key("a", "b\nc")));
        assertFalse(Arrays.equals(HealthDefaultsRecord.key("", "a"), HealthDefaultsRecord.key("a", "")));
        assertArrayEquals(HealthDefaultsRecord.key("домен", "ключ"), HealthDefaultsRecord.key("домен", "ключ"));
    }

    @Test
    public void mirrorAadCannotBeReusedAsAnObservationOrAnotherEntity() {
        String token = "a".repeat(64);
        assertFalse(Arrays.equals(HealthDefaultsRecord.aad(token, "DEFAULTS", token, token), HealthObservationCipher.aad(token, "DEFAULTS", token, token)));
        assertFalse(Arrays.equals(HealthDefaultsRecord.aad(token, "DEFAULTS", token, token), HealthDefaultsRecord.aad(token, "PROTECTED_DEFAULTS", token, token)));
        assertThrows(IllegalArgumentException.class, () -> HealthDefaultsRecord.aad(token, "SOURCE", token, token));
        assertThrows(IllegalArgumentException.class, () -> HealthDefaultsRecord.aad("", "DEFAULTS", token, token));
    }

    @Test
    public void loggingNeverContainsKeysDomainsValuesOrRawBytes() {
        try (var data = readDefaults(dictionary(pair(0, BridgeTestProto.fieldString(5, "private-value"))));
             var record = HealthDefaultsRecord.decode(DEFAULTS, "23S303", HealthDefaultsRecord.encode(data, data.entries().get(0)))) {
            String log = data.toString() + data.entries().get(0) + record;
            for (String secret : new String[]{"private-domain", "secret-key", "private-value"}) {
                assertFalse(log.contains(secret));
            }
        }
    }

    // --- NativeHealthIncomingPolicyTest ---

    private static final UUID PAIR = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID LOCAL = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID PEER = UUID.fromString("B59F434C-081D-55BD-AD10-DE8FB3B8D77E");
    private static final UUID HEALTH = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID RESTORE_EPOCH = UUID.fromString("00000000-0000-0000-0000-000000000005");
    private static final UUID CURRENT_EPOCH = UUID.fromString("00000000-0000-0000-0000-000000000006");
    private static final UUID MESSAGE = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final NativeHealthSyncCodec.Identity IDENTITY = new NativeHealthSyncCodec.Identity(17, PAIR, HEALTH);

    private static HealthSyncStateStore.State profile(HealthSyncStateStore.Phase phase) {
        boolean none = phase == HealthSyncStateStore.Phase.NONE;
        return new HealthSyncStateStore.State(PAIR, LOCAL, PEER, PAIR, 17, PAIR, HEALTH, HealthSyncStateStore.sourceFor(PAIR),
                1, phase, none ? null : MESSAGE, none ? null : MESSAGE, none ? null : RESTORE_EPOCH, none ? 0 : 1, none ? 0 : 1000);
    }

    private static NativeHealthIncomingPolicy.Context context() {
        return new NativeHealthIncomingPolicy.Context(PAIR, LOCAL, PEER, CURRENT_EPOCH, "23S303");
    }

    private static NativeHealthIncomingPolicy.Message message(UUID pair, UUID epoch, int id, boolean response,
                                                              NativeHealthSyncCodec.Identity identity, boolean changes, boolean status) {
        return new NativeHealthIncomingPolicy.Message(pair, epoch, id, response, identity, changes, status);
    }

    private static NativeHealthIncomingPolicy.Result inspect(NativeHealthIncomingPolicy.Message message) {
        return NativeHealthIncomingPolicy.inspect(context(), profile(HealthSyncStateStore.Phase.REMOTE_FINISHED), message);
    }

    private static NativeHealthIncomingPolicy.Message changes() {
        return message(PAIR, CURRENT_EPOCH, 2, false, IDENTITY, true, false);
    }

    @Test
    public void matchedChangeAndSpeculativeRequestsBecomeEligibleAcrossFinishedRestoreEpoch() {
        for (int id : new int[]{2, 7}) {
            var result = inspect(message(PAIR, CURRENT_EPOCH, id, false, IDENTITY, true, false));
            assertTrue(result.eligible());
            assertEquals(NativeHealthIncomingPolicy.Reason.MATCHED, result.reason());
            assertTrue(result.restoreComplete());
            assertTrue(result.protocolMatches());
            assertTrue(result.identityMatches());
        }
    }

    @Test
    public void everyUnfinishedRestorePhaseHoldsRatherThanTreatingTransportAckAsFinish() {
        for (var phase : HealthSyncStateStore.Phase.values()) {
            if (phase != HealthSyncStateStore.Phase.REMOTE_FINISHED) {
                var result = NativeHealthIncomingPolicy.inspect(context(), profile(phase), changes());
                assertEquals(NativeHealthIncomingPolicy.Reason.RESTORE_INCOMPLETE, result.reason());
                assertFalse(result.eligible());
                assertFalse(result.restoreComplete());
            }
        }
    }

    @Test
    public void bothPairingIdentitiesMustMatchAndAreNeverAdoptedFromMessage() {
        for (var identity : new NativeHealthSyncCodec.Identity[]{new NativeHealthSyncCodec.Identity(17, PEER, HEALTH),
                new NativeHealthSyncCodec.Identity(17, PAIR, LOCAL)}) {
            var result = inspect(message(PAIR, CURRENT_EPOCH, 2, false, identity, true, false));
            assertEquals(NativeHealthIncomingPolicy.Reason.IDENTITY_MISMATCH, result.reason());
            assertFalse(result.eligible());
            assertFalse(result.identityMatches());
        }
    }

    @Test
    public void oldReplayAndDisconnectedWorkerNeverBecomeFreshEligibleTransactions() {
        var replay = inspect(message(PAIR, RESTORE_EPOCH, 7, false, IDENTITY, true, false));
        assertEquals(NativeHealthIncomingPolicy.Reason.STALE_EPOCH, replay.reason());
        assertTrue(replay.identityMatches());
        var disconnected = new NativeHealthIncomingPolicy.Context(PAIR, LOCAL, PEER, null, "23S303");
        assertEquals(NativeHealthIncomingPolicy.Reason.STALE_EPOCH,
                NativeHealthIncomingPolicy.inspect(disconnected, profile(HealthSyncStateStore.Phase.REMOTE_FINISHED), changes()).reason());
    }

    @Test
    public void responsesAndOtherRequestsAreSeparatePipelines() {
        for (int id : new int[]{1, 3, 4, 5, 6, 8, 65535}) {
            assertEquals(NativeHealthIncomingPolicy.Reason.UNSUPPORTED_DIRECTION,
                    inspect(message(PAIR, CURRENT_EPOCH, id, false, IDENTITY, true, false)).reason());
        }
        assertEquals(NativeHealthIncomingPolicy.Reason.UNSUPPORTED_DIRECTION,
                inspect(message(PAIR, CURRENT_EPOCH, 2, true, IDENTITY, true, false)).reason());
    }

    @Test
    public void foreignPairAndWrongLocalOrPeerBindingsNeverUseCurrentProfile() {
        assertEquals(NativeHealthIncomingPolicy.Reason.FOREIGN_PAIR,
                inspect(message(LOCAL, CURRENT_EPOCH, 2, false, IDENTITY, true, false)).reason());
        for (var context : new NativeHealthIncomingPolicy.Context[]{
                new NativeHealthIncomingPolicy.Context(LOCAL, LOCAL, PEER, CURRENT_EPOCH, "23S303"),
                new NativeHealthIncomingPolicy.Context(PAIR, HEALTH, PEER, CURRENT_EPOCH, "23S303"),
                new NativeHealthIncomingPolicy.Context(PAIR, LOCAL, HEALTH, CURRENT_EPOCH, "23S303")}) {
            assertEquals(NativeHealthIncomingPolicy.Reason.FOREIGN_PAIR,
                    NativeHealthIncomingPolicy.inspect(context, profile(HealthSyncStateStore.Phase.REMOTE_FINISHED), changes()).reason());
        }
    }

    @Test
    public void unknownBuildAndUnavailableProfileStayHeld() {
        assertEquals(NativeHealthIncomingPolicy.Reason.PROFILE_UNAVAILABLE,
                NativeHealthIncomingPolicy.inspect(context(), null, changes()).reason());
        var unknown = new NativeHealthIncomingPolicy.Context(PAIR, LOCAL, PEER, CURRENT_EPOCH, "24R365");
        assertEquals(NativeHealthIncomingPolicy.Reason.FOREIGN_BUILD,
                NativeHealthIncomingPolicy.inspect(unknown, profile(HealthSyncStateStore.Phase.REMOTE_FINISHED), changes()).reason());
    }

    @Test
    public void oldFutureNegativeAndUnsignedProtocolVersionsDoNotFabricateNegotiatedStores() {
        for (int version : new int[]{0, 16, 18, -1, Integer.MIN_VALUE}) {
            var result = inspect(message(PAIR, CURRENT_EPOCH, 2, false, new NativeHealthSyncCodec.Identity(version, PAIR, HEALTH), true, false));
            assertEquals(NativeHealthIncomingPolicy.Reason.PROTOCOL_VERSION, result.reason());
            assertFalse(result.protocolMatches());
        }
    }

    @Test
    public void nativeEmptyRequestSkipsIdentityValidationButStillCannotAdvanceData() {
        var mismatch = new NativeHealthSyncCodec.Identity(17, LOCAL, PEER);
        var result = inspect(message(PAIR, CURRENT_EPOCH, 2, false, mismatch, false, false));
        assertEquals(NativeHealthIncomingPolicy.Outcome.EMPTY, result.outcome());
        assertFalse(result.eligible());
        assertFalse(result.identityMatches());
        assertEquals(NativeHealthIncomingPolicy.Reason.IDENTITY_MISMATCH,
                inspect(message(PAIR, CURRENT_EPOCH, 2, false, mismatch, false, true)).reason());
        assertTrue(inspect(message(PAIR, CURRENT_EPOCH, 2, false, IDENTITY, false, true)).eligible());
    }

    @Test
    public void missingInputIsRejectedAndDiagnosticsContainNoIdentities() {
        assertThrows(IllegalArgumentException.class, () -> NativeHealthIncomingPolicy.inspect(null, null, changes()));
        assertThrows(IllegalArgumentException.class, () -> NativeHealthIncomingPolicy.inspect(context(), null, null));
        for (String text : new String[]{context().toString(), changes().toString(), inspect(changes()).toString()}) {
            for (UUID id : new UUID[]{PAIR, LOCAL, PEER, HEALTH, RESTORE_EPOCH, CURRENT_EPOCH}) {
                assertFalse(text.contains(id.toString()));
            }
        }
    }

    // --- NativeHealthReceivePolicyTest ---

    private static final String QUANTITY = "0802 4a021004 ";

    private static NativeHealthReceivePolicy.Plan plan(String wire, Long sequence, NativeHealthReceivePolicy.ReceivedAnchors anchors) {
        try (var change = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE, BridgeTestBytes.hex(wire))) {
            return NativeHealthReceivePolicy.prepare(change, "23S303", sequence, anchors);
        }
    }

    private static NativeHealthReceivePolicy.Plan range(String wire, long last) {
        return plan(QUANTITY + wire, 0L, entity -> last);
    }

    @Test
    public void finalChunkUsesReceived3AndValidated5OnlyAfterDataApplied() {
        var result = range("1000 180a 4001 3800 520408001000", 0);
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, result.outcome());
        assertEquals(Long.valueOf(0), result.afterDataApplied().expectedSequence());
        assertEquals(Long.valueOf(10), result.afterDataApplied().receivedAnchor());
        assertEquals(Long.valueOf(10), result.afterDataApplied().validatedAnchor());
        assertEquals(Long.valueOf(0), result.version().minimum());
        assertEquals(Long.valueOf(0), result.version().current());
    }

    @Test
    public void intermediateSequenceNeverAdvancesEitherAnchorEvenWithDoneAbsent() {
        var absent = range("1000 180a 3800", 0);
        var falseDone = range("1000 180a 4000 3800", 0);
        for (var result : new NativeHealthReceivePolicy.Plan[]{absent, falseDone}) {
            assertEquals(Long.valueOf(1), result.afterDataApplied().expectedSequence());
            assertNull(result.afterDataApplied().receivedAnchor());
            assertNull(result.afterDataApplied().validatedAnchor());
        }
    }

    @Test
    public void sequenceAbsentUpdatesAnchorsDespiteAbsentDoneButDoesNotInventSequence() {
        var result = range("1000 180a", 0);
        assertNull(result.afterDataApplied().expectedSequence());
        assertEquals(Long.valueOf(10), result.afterDataApplied().receivedAnchor());
        assertFalse(result.version().present());
        assertNull(result.version().current());
        assertEquals(0, result.version().projectedCurrent());
    }

    @Test
    public void zeroSequenceRestartsAnyExpectedSequenceAndNonzeroMustMatch() {
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, plan(QUANTITY + "3001 3800", 99L, e -> null).outcome());
        var mismatch = plan(QUANTITY + "3001 3802", 1L, e -> null);
        assertEquals(NativeHealthReceivePolicy.Reason.OUT_OF_ORDER, mismatch.reason());
        assertEquals(Integer.valueOf(0x57a), mismatch.nativeError());
        assertNull(mismatch.afterDataApplied());
        assertEquals(NativeHealthReceivePolicy.Reason.SEQUENCE_STATE_UNAVAILABLE, plan(QUANTITY + "3001 3802", null, e -> null).reason());
        assertEquals(Long.valueOf(3), plan(QUANTITY + "3001 3802", 2L, e -> null).afterDataApplied().expectedSequence());
    }

    @Test
    public void fullWidthSequenceUsesNativeSignedBitsAndAddWrap() {
        var max = plan(QUANTITY + "3001 38ffffffffffffffff7f", Long.MAX_VALUE, e -> null);
        assertEquals(Long.valueOf(Long.MIN_VALUE), max.afterDataApplied().expectedSequence());
        var negative = plan(QUANTITY + "3001 38ffffffffffffffffff01", -1L, e -> null);
        assertEquals(Long.valueOf(0), negative.afterDataApplied().expectedSequence());
    }

    @Test
    public void speculativeSupportedBranchesSkipAllAnchorLookupsAndNeverAdvanceAnchors() {
        for (String wire : new String[]{QUANTITY, "0801 4a021002 ", "0810 4a021010 ", "0811 4a021011 "}) {
            var result = plan(wire + "3001 4001 3800 2a02080a", null, e -> {
                throw new AssertionError("Native speculative branch queried anchors");
            });
            assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, result.outcome());
            assertEquals(Long.valueOf(0), result.afterDataApplied().expectedSequence());
            assertNull(result.afterDataApplied().receivedAnchor());
            assertNull(result.afterDataApplied().validatedAnchor());
        }
    }

    @Test
    public void sourceAndDeviceHaveNoNativeSpeculativeSelectorAndRejectWithCode100() {
        for (String wire : new String[]{"080a 4a02100b ", "080c 4a02100d "}) {
            var result = plan(wire + "3001", null, e -> {
                throw new AssertionError("Unsupported speculative branch queried anchors");
            });
            assertEquals(NativeHealthReceivePolicy.Reason.UNSUPPORTED_SPECULATIVE, result.reason());
            assertEquals(Integer.valueOf(100), result.nativeError());
            assertNull(result.afterDataApplied());
        }
    }

    @Test
    public void completedNonSpeculativeSourceAndDeviceChangesAreAccepted() {
        for (String wire : new String[]{"080a 4a02100b ", "080c 4a02100d "}) {
            var result = plan(wire + "1000 180a 3800 4001", 0L, e -> 0L);
            assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, result.outcome());
            assertEquals(NativeHealthReceivePolicy.Reason.CONTROL_VALID, result.reason());
            assertEquals(Long.valueOf(0), result.afterDataApplied().expectedSequence());
            assertEquals(Long.valueOf(10), result.afterDataApplied().receivedAnchor());
            assertEquals(Long.valueOf(10), result.afterDataApplied().validatedAnchor());
        }
    }

    @Test
    public void unavailableReceivedStateIsHeldAndNeverFilledWithRemoteReportedAnchors() {
        var result = plan(QUANTITY + "1000 180a", null, e -> null);
        assertEquals(NativeHealthReceivePolicy.Outcome.HELD, result.outcome());
        assertEquals(NativeHealthReceivePolicy.Reason.RECEIVED_STATE_UNAVAILABLE, result.reason());
        assertNull(result.nativeError());
    }

    @Test
    public void coveredRangeIsStrictOnStartAndReturnsNoSequenceOrAnchorEffect() {
        var covered = range("1000 180a 4001 3800", 10);
        assertEquals(NativeHealthReceivePolicy.Outcome.ALREADY_APPLIED, covered.outcome());
        assertNull(covered.afterDataApplied());
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, range("100a 180a", 10).outcome());
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, range("1000 180b", 10).outcome());
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, range("1000 1800", 0).outcome());
    }

    @Test
    public void missingNegativeReversedAndGappedRangesRejectWithNativeAnchorError1400() {
        for (String wire : new String[]{"1000", "1800", "10ffffffffffffffffff01 1800", "100a 1809", "100b 180c"}) {
            var result = range(wire, 10);
            assertEquals(NativeHealthReceivePolicy.Outcome.REJECTED, result.outcome());
            assertEquals(Integer.valueOf(0x578), result.nativeError());
            assertNull(result.afterDataApplied());
        }
        assertEquals(NativeHealthReceivePolicy.Reason.INVALID_LAST_ANCHOR, range("1000 180a", -1).reason());
    }

    @Test
    public void dependenciesRequireReceivedRatherThanValidatedAnchorsAndEqualIsEnough() {
        String wire = QUANTITY + "1000 180a 2a08080a10071a02100b"; // Source dependency7.
        var result = plan(wire, null, e -> e == NativeHealthReceivePolicy.Entity.SOURCE ? 6L : 0L);
        assertEquals(NativeHealthReceivePolicy.Reason.DEPENDENCY_GAP, result.reason());
        result = plan(wire, null, e -> e == NativeHealthReceivePolicy.Entity.SOURCE ? 7L : 0L);
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, result.outcome());
    }

    @Test
    public void duplicateRequiredEntityRetainsLastNativeSetAnchorValue() {
        String wire = QUANTITY + "1000 180a 2a04080a1007 2a04080a1005";
        assertEquals(NativeHealthReceivePolicy.Outcome.REQUIRES_DATA_TRANSACTION, plan(wire, null, e -> e == NativeHealthReceivePolicy.Entity.SOURCE ? 5L : 0L).outcome());
        wire = QUANTITY + "1000 180a 2a04080a1005 2a04080a1007";
        assertEquals(NativeHealthReceivePolicy.Reason.DEPENDENCY_GAP, plan(wire, null, e -> e == NativeHealthReceivePolicy.Entity.SOURCE ? 5L : 0L).reason());
    }

    @Test
    public void malformedRequiredMapIsCheckedBeforeCoveredRange() {
        for (String dependency : new String[]{"2a02080a", "2a0d080a10ffffffffffffffffff01"}) {
            var result = range("1000 180a " + dependency, 10);
            assertEquals(NativeHealthReceivePolicy.Reason.INVALID_REQUIRED_MAP, result.reason());
        }
    }

    @Test
    public void higherRemoteVersionUpdatesReceivedButDoesNotValidateThatVersion() {
        var result = range("1000 180a 520408001001", 0);
        assertEquals(Long.valueOf(10), result.afterDataApplied().receivedAnchor());
        assertNull(result.afterDataApplied().validatedAnchor());
        // Preserve uint32 bits; native validated comparison itself uses signed w-registers.
        result = range("1000 180a 520610ffffffff0f", 0);
        assertEquals(Long.valueOf(4294967295L), result.version().current());
        assertEquals(Long.valueOf(10), result.afterDataApplied().validatedAnchor());
    }

    @Test
    public void unknownNamespaceEntityMalformedVersionOrForeignBuildHoldWithoutFallback() {
        for (String wire : new String[]{"0802 4a06108480808010 3001", "0802 4a040a001004 3001", QUANTITY + "3001 52021080", QUANTITY + "3001 52021800"}) {
            assertEquals(NativeHealthReceivePolicy.Outcome.HELD, plan(wire, null, e -> null).outcome());
        }
        try (var change = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE, BridgeTestBytes.hex(QUANTITY + "3001"))) {
            assertEquals(NativeHealthReceivePolicy.Reason.FOREIGN_BUILD, NativeHealthReceivePolicy.prepare(change, "24R365", null, e -> null).reason());
        }
    }

    @Test
    public void unsignedVersionRangeRejectsOverflowDuplicateWrongWireAndPreservesAbsence() {
        try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.VERSION_RANGE, BridgeTestBytes.hex("10ffffffff0f"))) {
            assertNull(node.uint32(1));
            assertEquals(Long.valueOf(4294967295L), node.uint32(2));
            assertThrows(IllegalArgumentException.class, () -> node.int32(2));
        }
        for (String wire : new String[]{"108080808010", "10ffffffffffffffffff01", "10001000", "1200"}) {
            assertThrows(IllegalArgumentException.class, () -> NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.VERSION_RANGE, BridgeTestBytes.hex(wire)));
        }
    }

    @Test
    public void plansAndEffectsNeverExposeSequencesAnchorsVersionsInStringification() {
        var result = range("1000 180a 4001 3800", 0);
        assertEquals("Health receive plan (values withheld)", result.toString());
        assertEquals("Post-apply Health effect (values withheld)", result.afterDataApplied().toString());
        assertEquals("Native Health version (values withheld)", result.version().toString());
    }

    // --- NativeHealthRegistryBindingTest ---

    private static final UUID REG_PAIR = UUID.randomUUID();
    private static final UUID REG_EPOCH = UUID.randomUUID();
    private static final UUID REG_LOCAL = UUID.randomUUID();
    private static final UUID REG_PEER = UUID.randomUUID();
    private static final UUID REGISTRY = UUID.randomUUID();

    private static HealthRegistryObservationCodec.Observation observation(String build, UUID remote) {
        return new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, "Watch7,5", build, remote);
    }

    private static NativeHealthRegistryBinding.Binding bind(HealthRegistryObservationCodec.Observation observed, UUID registry, String build) {
        return NativeHealthRegistryBinding.bind(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, observed, registry, build);
    }

    @Test
    public void localEntryUsesReservedNrUuidAndNeverPeerOrApplicationOwnerUuid() {
        UUID peerRegistry = UUID.randomUUID();
        var binding = bind(observation(null, peerRegistry), REGISTRY, "23S303");
        assertEquals(REGISTRY, binding.registry());
        assertNotEquals(REG_PAIR, binding.registry());
        assertNotEquals(peerRegistry, binding.registry());
        assertEquals("Watch7,5", binding.product());
        assertEquals("23S303", binding.build());
        assertEquals(binding, bind(observation("23S303", null), REGISTRY, "23S303"));
    }

    @Test
    public void conflictingBuildUnknownFirmwareUnknownModelAndMissingReservedIdentityRefuse() {
        assertThrows(IllegalArgumentException.class, () -> bind(observation("23S304", null), REGISTRY, "23S303"));
        assertThrows(IllegalArgumentException.class, () -> bind(observation(null, null), REGISTRY, null));
        assertThrows(IllegalArgumentException.class, () -> bind(observation(null, null), REGISTRY, "24R365"));
        assertThrows(IllegalArgumentException.class, () -> bind(observation(null, null), REGISTRY, "20R361"));
        assertThrows(IllegalArgumentException.class, () -> bind(observation(null, null), null, "23S303"));
        assertThrows(IllegalArgumentException.class, () -> bind(observation(null, null), new UUID(0, 0), "23S303"));
        var unsupportedModel = new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, "Watch3,4", null, null);
        assertThrows(IllegalArgumentException.class, () -> bind(unsupportedModel, REGISTRY, "23S303"));
        var unknownModel = new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, "Watch9,9", null, null);
        assertThrows(IllegalArgumentException.class, () -> bind(unknownModel, REGISTRY, "23S620"));
        // SE 3 and Series 11 bind cleanly on verified watchOS 26 trains.
        var s11 = new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, "Watch7,17", "23U67", null);
        assertEquals("Watch7,17", bind(s11, REGISTRY, "23U67").product());
        var se3 = new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, "Watch7,15", "23R350", null);
        assertEquals("Watch7,15", bind(se3, REGISTRY, "23R350").product());
    }

    @Test
    public void staleForeignRegistryEvidenceNeverCreatesALocalBinding() {
        for (var foreign : List.of(new HealthRegistryObservationCodec.Observation(UUID.randomUUID(), REG_EPOCH, REG_LOCAL, REG_PEER, "Watch7,5", null, null),
                new HealthRegistryObservationCodec.Observation(REG_PAIR, UUID.randomUUID(), REG_LOCAL, REG_PEER, "Watch7,5", null, null),
                new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, UUID.randomUUID(), REG_PEER, "Watch7,5", null, null),
                new HealthRegistryObservationCodec.Observation(REG_PAIR, REG_EPOCH, REG_LOCAL, UUID.randomUUID(), "Watch7,5", null, null))) {
            assertThrows(IllegalArgumentException.class, () -> bind(foreign, REGISTRY, "23S303"));
        }
    }

    private static NanoRegistryPropertyCodec.Property property(String name, NanoRegistryPropertyCodec.PropertyValue value) {
        return new NanoRegistryPropertyCodec.Property(name, value);
    }

    private static HealthRegistryObservationCodec.Observation decodeSnapshot(boolean full, List<NanoRegistryPropertyCodec.Property> properties) {
        var snapshot = new NanoRegistryPropertyCodec.PropertiesChanged(full, properties, null);
        byte[] wire = NanoRegistryPropertyCodec.encodePropertiesChanged(snapshot);
        var received = NanoRegistryPropertyCodec.decodePropertiesChanged(wire);
        try {
            return HealthRegistryObservationCodec.fromSnapshot(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, received);
        } finally {
            snapshot.destroy();
            received.destroy();
            BridgeTestBytes.wipe(wire);
        }
    }

    @Test
    public void fullMiniStoreWithAbsentBuildAndPairingIdRemainsExplicitlyPartial() {
        var observed = decodeSnapshot(true, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch7,5"))));
        assertNull(observed.build());
        assertNull(observed.nativePairing());
        assertEquals(observed, HealthRegistryObservationCodec.decode(HealthRegistryObservationCodec.encode(observed)));
        assertEquals(REGISTRY, bind(observed, REGISTRY, "23S303").registry());
    }

    @Test
    public void asciiDataRepresentationIsExactAndDoesNotTrimOrDecodeArchiveBytes() {
        var observed = decodeSnapshot(true, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.data("Watch7,5".getBytes(StandardCharsets.US_ASCII))),
                property("systemBuildVersion", NanoRegistryPropertyCodec.PropertyValue.data("23S303".getBytes(StandardCharsets.US_ASCII)))));
        assertEquals("Watch7,5", observed.product());
        assertEquals("23S303", observed.build());
        for (byte[] invalid : new byte[][]{" Watch7,5".getBytes(StandardCharsets.US_ASCII), "Watch7,5\u0000".getBytes(StandardCharsets.US_ASCII), new byte[]{(byte) 0xc0}, new byte[65]}) {
            assertThrows(IllegalArgumentException.class, () -> decodeSnapshot(true, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.data(invalid)))));
        }
    }

    @Test
    public void absentUnavailableProductIncrementalAndDuplicateSelectedPropertiesRefuse() {
        assertThrows(IllegalArgumentException.class, () -> decodeSnapshot(true, List.of(property("systemBuildVersion", NanoRegistryPropertyCodec.PropertyValue.string("23S303")))));
        assertThrows(IllegalArgumentException.class, () -> decodeSnapshot(true, List.of(property("productType", null))));
        assertThrows(IllegalArgumentException.class, () -> decodeSnapshot(false, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch7,5")))));
        assertThrows(IllegalArgumentException.class, () -> decodeSnapshot(true, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch7,5")),
                property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch7,4")))));
    }

    @Test
    public void diagnosticsExposeOnlySelectedPropertyPresenceAndRepresentation() {
        var snapshot = new NanoRegistryPropertyCodec.PropertiesChanged(true, List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch7,5")),
                property("systemBuildVersion", null), property("serialNumber", NanoRegistryPropertyCodec.PropertyValue.string("PRIVATE-SERIAL"))), null);
        try {
            assertEquals("full=true productType=STRING systemBuildVersion=UNSET pairingID=ABSENT", HealthRegistryObservationCodec.describe(snapshot));
        } finally {
            snapshot.destroy();
        }
    }

    @Test
    public void registryObservationIpcNeverAcceptsUnknownOrNonStringBuild() {
        byte[] wire = HealthRegistryObservationCodec.encode(observation(null, null));
        Map<Object, Object> map = new LinkedHashMap<>((Map<?, ?>) AppleBinaryPropertyList.decode(wire));
        map.put("build", 23L);
        assertThrows(IllegalArgumentException.class, () -> HealthRegistryObservationCodec.decode(AppleBinaryPropertyList.encode(map)));
        map.remove("build");
        map.put("unknown", true);
        assertThrows(IllegalArgumentException.class, () -> HealthRegistryObservationCodec.decode(AppleBinaryPropertyList.encode(map)));
    }

    @Test
    public void extractUnboundValidatesFullSnapshotUpfrontAndBindsIdenticallyToFromSnapshot() {
        byte[] pairingBytes = new byte[16];
        java.nio.ByteBuffer.wrap(pairingBytes)
                .putLong(REGISTRY.getMostSignificantBits())
                .putLong(REGISTRY.getLeastSignificantBits());
        NanoRegistryPropertyCodec.PropertiesChanged full = new NanoRegistryPropertyCodec.PropertiesChanged(
                true,
                List.of(
                        property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch6,18")),
                        property("systemBuildVersion", NanoRegistryPropertyCodec.PropertyValue.string("22U95")),
                        property("pairingID", NanoRegistryPropertyCodec.PropertyValue.uuid(pairingBytes))),
                null);
        NanoRegistryPropertyCodec.PropertiesChanged partial = new NanoRegistryPropertyCodec.PropertiesChanged(
                false,
                List.of(property("productType", NanoRegistryPropertyCodec.PropertyValue.string("Watch6,18"))),
                null);
        try {
            HealthRegistryObservationCodec.UnboundObservation unbound =
                    HealthRegistryObservationCodec.extractUnbound(full);
            assertEquals("Watch6,18", unbound.product());
            assertEquals("22U95", unbound.build());
            assertEquals(REGISTRY, unbound.nativePairing());
            assertEquals(
                    HealthRegistryObservationCodec.fromSnapshot(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER, full),
                    unbound.bind(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_PEER));
            assertThrows(IllegalArgumentException.class, () -> HealthRegistryObservationCodec.extractUnbound(null));
            assertThrows(IllegalArgumentException.class, () -> HealthRegistryObservationCodec.extractUnbound(partial));
            assertThrows(IllegalArgumentException.class, () -> unbound.bind(REG_PAIR, REG_EPOCH, REG_LOCAL, REG_LOCAL));
        } finally {
            full.destroy();
            partial.destroy();
            BridgeTestBytes.wipe(pairingBytes);
        }
    }
}
