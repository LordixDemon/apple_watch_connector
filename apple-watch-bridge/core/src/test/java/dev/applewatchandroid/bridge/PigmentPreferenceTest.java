package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class PigmentPreferenceTest {

    private static final long NOW = 1791253000000L;
    private static final double SOURCE = 812945799;
    private static final UUID PAIR = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID EPOCH = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final List<String> NAMES = List.of("standard.navyBlue", "zeus.fall2025.bleuHydra");
    private static final List<String> MIRROR_NAMES = List.of("standard.blue", "zeus.unknown");
    private static final List<String> AUTOMATIC = List.of("standard.blue", "standard.red", "automatic.unknown");
    // Independent Python plistlib fixtures; these are arrays at the plist root.
    private static final byte[] NATIVE_ARRAY = BridgeTestBytes.hex("62706c6973743030a201025f10117374616e646172642e6e617679426c75655f10177a6575732e66616c6c323032352e626c65754879647261080b1f0000000000000101000000000000000300000000000000000000000000000039");
    private static final byte[] EMPTY_ARRAY = BridgeTestBytes.hex("62706c6973743030a0080000000000000101000000000000000100000000000000000000000000000009");

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // --- PigmentPreferenceCodecTest ---

    @Test
    public void readsIndependentRootArrayAndRejectsWrappedOrMixedValues() {
        assertEquals(NAMES, BinaryPropertyListCodec.decodeStringArray(NATIVE_ARRAY));
        assertEquals(List.of(), BinaryPropertyListCodec.decodeStringArray(EMPTY_ARRAY));
        assertArrayEquals(NATIVE_ARRAY, BinaryPropertyListCodec.encodeStringArray(NAMES));
        assertArrayEquals(EMPTY_ARRAY, BinaryPropertyListCodec.encodeStringArray(List.of()));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.decodeStringArray(
                BinaryPropertyListCodec.encodeDictionary(Map.of("SelectedPigmentList", NAMES))));
        assertThrows(IllegalArgumentException.class, () -> BinaryPropertyListCodec.decodeStringArray(BridgeTestBytes.hex(
                "62706c6973743030a10109080a000000000000010100000000000000020000000000000000000000000000000b")));
    }

    @Test
    public void nativeNpsListIncludesUnknownNamesWithoutCatalogFiltering() {
        var reports = PigmentPreferenceCodec.decodeObserved(report(PigmentPreferenceCodec.DOMAIN,
                PigmentPreferenceCodec.KEY, NATIVE_ARRAY, SOURCE), NOW);
        assertEquals(1, reports.size());
        assertEquals(NAMES, reports.get(0).names());
        assertEquals(SOURCE, reports.get(0).sourceTimestamp(), 0);
        assertThrows(UnsupportedOperationException.class, () -> reports.get(0).names().clear());
    }

    @Test
    public void aMalformedAutomaticValueDoesNotEraseTheCompleteSelectedReportInTheSinglePass() {
        var selected = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY, NATIVE_ARRAY, true, SOURCE);
        var invalid = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                BinaryPropertyListCodec.encodeBoolean(true), true, SOURCE);
        var message = new PairedSyncCodec.UserDefaultsMessage(SOURCE, PigmentPreferenceCodec.DOMAIN, List.of(selected, invalid), false);
        byte[] wire = PairedSyncCodec.encode(message);
        try {
            var decoded = PigmentPreferenceCodec.decodeObservedLists(wire, NOW);
            assertEquals(NAMES, decoded.get(PigmentPreferenceCodec.KEY).get(0).names());
            assertTrue(decoded.get(PigmentPreferenceCodec.AUTO_KEY).isEmpty());
            assertThrows(UnsupportedOperationException.class, () -> decoded.clear());
        } finally {
            message.destroy();
            selected.destroy();
            invalid.destroy();
            BridgeTestBytes.wipe(wire);
        }
    }

    @Test
    public void deletionIsUnknownButEmptyArrayIsKnownEmpty() {
        var removed = PigmentPreferenceCodec.decodeObserved(report(PigmentPreferenceCodec.DOMAIN,
                PigmentPreferenceCodec.KEY, null, SOURCE), NOW);
        assertNull(removed.get(0).names());
        var empty = PigmentPreferenceCodec.decodeObserved(report(PigmentPreferenceCodec.DOMAIN,
                PigmentPreferenceCodec.KEY, EMPTY_ARRAY, SOURCE), NOW);
        assertEquals(List.of(), empty.get(0).names());
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.encodeChange(
                removed.get(0), Map.of("standard.blue", true), NOW));
    }

    @Test
    public void wrongDomainOrKeyMalformedDuplicateOrFutureCannotReplaceSelection() {
        assertTrue(PigmentPreferenceCodec.decodeObserved(report("com.apple.nano",
                PigmentPreferenceCodec.KEY, NATIVE_ARRAY, SOURCE), NOW).isEmpty());
        assertTrue(PigmentPreferenceCodec.decodeObserved(report(PigmentPreferenceCodec.DOMAIN,
                "AutoSelectedPigmentList", NATIVE_ARRAY, SOURCE), NOW).isEmpty());
        for (byte[] value : List.of(new byte[]{0}, BinaryPropertyListCodec.encodeBoolean(true),
                BinaryPropertyListCodec.encodeStringArray(List.of("standard.blue", "standard.blue")))) {
            assertTrue(PigmentPreferenceCodec.decodeObserved(report(PigmentPreferenceCodec.DOMAIN,
                    PigmentPreferenceCodec.KEY, value, SOURCE), NOW).isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.decodeObserved(
                report(PigmentPreferenceCodec.DOMAIN, PigmentPreferenceCodec.KEY, NATIVE_ARRAY, SOURCE + 7), NOW));
        assertThrows(IllegalArgumentException.class, () -> new PigmentPreferenceCodec.Report(NAMES, Double.NaN));
    }

    @Test
    public void observationsDiscardOldTimestampsAndNeverCrossPairOrSession() {
        var observation = new PigmentPreferenceObservation();
        var report = new PigmentPreferenceCodec.Report(NAMES, SOURCE);
        assertTrue(observation.observe(PAIR, EPOCH, List.of(report), NOW));
        assertFalse(observation.observe(PAIR, EPOCH,
                List.of(new PigmentPreferenceCodec.Report(List.of(), SOURCE)), NOW + 1));
        assertEquals(NAMES, observation.snapshot(PAIR, EPOCH).names());
        assertNull(observation.snapshot(UUID.randomUUID(), EPOCH));
        var nextEpoch = UUID.randomUUID();
        assertNull(observation.snapshot(PAIR, nextEpoch));
        assertTrue(observation.observe(PAIR, nextEpoch,
                List.of(new PigmentPreferenceCodec.Report(List.of(), SOURCE - 1)), NOW + 2));
        assertNull(observation.snapshot(PAIR, EPOCH));
        assertEquals(List.of(), observation.snapshot(PAIR, nextEpoch).names());
        assertTrue(observation.observe(PAIR, nextEpoch,
                List.of(new PigmentPreferenceCodec.Report(null, SOURCE)), NOW + 3));
        assertNull(observation.snapshot(PAIR, nextEpoch).names());
        assertFalse(observation.observe(PAIR, nextEpoch, List.of(report), NOW + 4));
        observation.clear();
        assertNull(observation.snapshot(PAIR, nextEpoch));
    }

    @Test
    public void completeBaselineCopyCannotBeMutatedByCaller() {
        var names = new ArrayList<>(NAMES);
        var report = new PigmentPreferenceCodec.Report(names, SOURCE);
        names.clear();
        assertEquals(NAMES, report.names());
    }

    @Test
    public void manualDeltaPreservesUnknownNamesAndWireUsesOriginalDomainAndRootArray() {
        var changes = Map.of("standard.navyBlue", false, "standard.blue", true);
        assertEquals(List.of("zeus.fall2025.bleuHydra", "standard.blue"),
                PigmentPreferenceCodec.merge(NAMES, changes));
        var payload = PigmentPreferenceCodec.encodeChange(new PigmentPreferenceCodec.Report(NAMES, SOURCE), changes, NOW);
        var message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            assertEquals("com.apple.NanoTimeKit", message.domain);
            assertEquals(812945800, message.timestamp, 0);
            assertEquals(1, keys.size());
            assertEquals("SelectedPigmentList", keys.get(0).key);
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertEquals(message.timestamp, keys.get(0).timestamp, 0);
            assertEquals(List.of("zeus.fall2025.bleuHydra", "standard.blue"),
                    BinaryPropertyListCodec.decodeStringArray(keys.get(0).value()));
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.encodeChange(
                new PigmentPreferenceCodec.Report(NAMES, SOURCE + 1), changes, NOW));
    }

    @Test
    public void invalidIdentitiesAndOversizeListsCannotBecomePreferenceWrites() {
        for (String name : List.of("", "standard.blue:0.25", "standard.\nblue", "x".repeat(257))) {
            assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.merge(NAMES, Map.of(name, true)));
        }
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.names(
                IntStream.range(0, 1024).mapToObj(i -> "native." + i).toList()));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCodec.names(
                IntStream.range(0, 129).mapToObj(i -> "x".repeat(250) + i).toList()));
    }

    @Test
    public void dispatcherAcceptsOnlyIncomingNpsInConnectedOwnedContext() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var notifications = new AtomicInteger();
        BridgeIpcDispatcher.OnPigmentPreferencesListener listener = notifications::incrementAndGet;
        dispatcher.addPigmentPreferencesListener(listener);
        byte[] payload = report(PigmentPreferenceCodec.DOMAIN, PigmentPreferenceCodec.KEY, NATIVE_ARRAY, SOURCE);
        try {
            dispatcher.updateConnectionState(false, "");
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 0, false, payload);
            assertNull(dispatcher.pigmentPreferences(PAIR, EPOCH));
            dispatcher.updateConnectionState(true, "");
            deliver(dispatcher, "com.apple.other", 0, false, payload);
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 1, false, payload);
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 2, false, payload);
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 0, true, payload);
            assertEquals(0, notifications.get());
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 0, false, payload);
            assertEquals(1, notifications.get());
            assertEquals(NAMES, dispatcher.pigmentPreferences(PAIR, EPOCH).names());
            deliver(dispatcher, PairedSyncCodec.FALLBACK_SERVICE, 2, false, payload);
            assertEquals(1, notifications.get()); // Backup cannot supply a timestamped baseline.
            deliver(dispatcher, PairedSyncCodec.FALLBACK_SERVICE, 0, false, payload);
            assertEquals(1, notifications.get()); // Duplicate native report does not re-publish.
            deliver(dispatcher, PairedSyncCodec.PREFERRED_SERVICE, 0, false, new byte[]{0});
            assertEquals(NAMES, dispatcher.pigmentPreferences(PAIR, EPOCH).names());
            dispatcher.updateConnectionState(false, "");
            assertNull(dispatcher.pigmentPreferences(PAIR, EPOCH));
        } finally {
            dispatcher.updateConnectionState(false, "");
            dispatcher.removePigmentPreferencesListener(listener);
        }
    }

    @Test
    public void preferredAndFallbackNativeUpdatesSurviveHalIpcToOwnedObservation() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var payload = report(PigmentPreferenceCodec.DOMAIN, PigmentPreferenceCodec.KEY, NATIVE_ARRAY, SOURCE);
        try {
            for (String route : List.of(PairedSyncCodec.PREFERRED_SERVICE, PairedSyncCodec.FALLBACK_SERVICE)) {
                dispatcher.updateConnectionState(false, "");
                dispatcher.updateConnectionState(true, "");
                assertTrue(PigmentPreferenceCodec.isObservationEnvelope(route, 0, false));
                assertFalse(PigmentPreferenceCodec.isObservationEnvelope(route, 2, false));
                assertFalse(PigmentPreferenceCodec.isObservationEnvelope(route, 0, true));
                try (var nativeEvent = new BridgeApplicationEventCodec.Event(route, 0, false, payload);
                     var ipcEvent = BridgeApplicationEventCodec.decode(BridgeApplicationEventCodec.encode(nativeEvent))) {
                    dispatcher.observeNativePreferences(ipcEvent, PAIR, EPOCH, NOW);
                    assertEquals(NAMES, dispatcher.pigmentPreferences(PAIR, EPOCH).names());
                }
            }
        } finally {
            dispatcher.updateConnectionState(false, "");
        }
        assertFalse(PigmentPreferenceCodec.isObservationEnvelope("com.apple.other", 0, false));
        assertFalse(PigmentPreferenceCodec.isObservationEnvelope(null, 0, false));
    }

    private static void deliver(BridgeIpcDispatcher dispatcher, String topic, int type, boolean response, byte[] payload) {
        try (var event = new BridgeApplicationEventCodec.Event(topic, type, response, payload)) {
            dispatcher.observeNativePreferences(event, PAIR, EPOCH, NOW);
        }
    }

    private static byte[] report(String domain, String key, byte[] value, double timestamp) {
        var field = new PairedSyncCodec.UserDefaultsKey(key, value, true, timestamp);
        var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, domain, List.of(field), false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            field.destroy();
            message.destroy();
        }
    }

    // --- PigmentPreferenceCommandTest ---

    private static PigmentPreferenceObservation.Value current(List<String> names, double source, long at) {
        return new PigmentPreferenceObservation.Value(PAIR, EPOCH, names, source, at);
    }

    private static String command(Map<String, Boolean> changes) {
        return PigmentPreferenceCommand.create(current(NAMES, SOURCE, NOW), PAIR, EPOCH, SOURCE, NAMES, changes, NOW);
    }

    @Test
    public void nativeManualDeltaPreservesUnknownColorsAndUsesOriginalNpsValue() {
        var changes = new LinkedHashMap<String, Boolean>();
        changes.put("standard.navyBlue", false);
        changes.put("standard.blue", true);
        String line = command(changes);
        var parsed = PigmentPreferenceCommand.parse(line);
        changes.clear();
        assertEquals(2, parsed.changes().size());
        assertThrows(UnsupportedOperationException.class, () -> parsed.changes().clear());
        byte[] payload = PigmentPreferenceCommand.nativePayload(parsed, current(NAMES, SOURCE, NOW), PAIR, EPOCH, NOW);
        var nativeMessage = PairedSyncCodec.decodeInbound(payload);
        var keys = nativeMessage.keys();
        try {
            assertEquals("com.apple.NanoTimeKit", nativeMessage.domain);
            assertEquals(812945800, nativeMessage.timestamp, 0);
            assertEquals(1, keys.size());
            assertEquals("SelectedPigmentList", keys.get(0).key);
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertEquals(List.of("zeus.fall2025.bleuHydra", "standard.blue"),
                    BinaryPropertyListCodec.decodeStringArray(keys.get(0).value()));
        } finally {
            nativeMessage.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    @Test
    public void unknownDeletedStaleFutureOrDifferentTargetCannotPrepareWrite() {
        for (var value : List.of(current(null, SOURCE, NOW), current(NAMES, SOURCE, NOW - 300001),
                current(NAMES, SOURCE, NOW + 1), current(NAMES, SOURCE, 0))) {
            assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                    value, PAIR, EPOCH, SOURCE, NAMES, Map.of("standard.blue", true), NOW));
        }
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                null, PAIR, EPOCH, SOURCE, NAMES, Map.of("standard.blue", true), NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                current(NAMES, SOURCE, NOW), EPOCH, EPOCH, SOURCE, NAMES, Map.of("standard.blue", true), NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                current(NAMES, SOURCE, NOW), PAIR, PAIR, SOURCE, NAMES, Map.of("standard.blue", true), NOW));
    }

    @Test
    public void changedBaselineAtBinderOrAfterQueueDelayNeverProducesNativePayload() {
        var value = current(NAMES, SOURCE, NOW);
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                value, PAIR, EPOCH, SOURCE - 1, NAMES, Map.of("standard.blue", true), NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                value, PAIR, EPOCH, SOURCE, List.of("standard.blue"), Map.of("standard.blue", true), NOW));
        var parsed = PigmentPreferenceCommand.parse(command(Map.of("standard.blue", true)));
        for (var changed : List.of(current(NAMES, SOURCE + 0.5, NOW),
                current(List.of("standard.navyBlue", "zeus.newColor"), SOURCE, NOW))) {
            assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.nativePayload(parsed, changed, PAIR, EPOCH, NOW));
        }
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.nativePayload(parsed, value, EPOCH, EPOCH, NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.nativePayload(parsed, value, PAIR, PAIR, NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.nativePayload(parsed, value, PAIR, EPOCH, NOW + 300001));
    }

    @Test
    public void emptyBaselineCanAddButDeletionNeverBecomesAnEmptyBaseline() {
        var empty = current(List.of(), SOURCE, NOW);
        var line = PigmentPreferenceCommand.create(empty, PAIR, EPOCH, SOURCE, List.of(), Map.of("standard.blue", true), NOW);
        assertNotNull(PigmentPreferenceCommand.nativePayload(PigmentPreferenceCommand.parse(line), empty, PAIR, EPOCH, NOW));
    }

    @Test
    public void exactPeerRepeatRenewsAnOldBaselineWithoutInventingANewerSourceChange() {
        var observation = new PigmentPreferenceObservation();
        var report = new PigmentPreferenceCodec.Report(NAMES, SOURCE);
        observation.observe(PAIR, EPOCH, List.of(report), NOW);
        long later = NOW + 300001;
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                observation.snapshot(PAIR, EPOCH), PAIR, EPOCH, SOURCE, NAMES, Map.of("standard.blue", true), later));
        assertTrue(observation.observe(PAIR, EPOCH, List.of(report), later));
        var refreshed = observation.snapshot(PAIR, EPOCH);
        assertEquals(SOURCE, refreshed.sourceTimestamp(), 0);
        assertEquals(later, refreshed.observedAt());
        String line = PigmentPreferenceCommand.create(refreshed, PAIR, EPOCH, SOURCE, NAMES,
                Map.of("standard.blue", true), later);
        assertNotNull(PigmentPreferenceCommand.nativePayload(PigmentPreferenceCommand.parse(line), refreshed, PAIR, EPOCH, later));
    }

    @Test
    public void reorderedPeerRepeatRenewsReceiptAndUsesTheSameNativeSetBaseline() {
        var observation = new PigmentPreferenceObservation();
        observation.observe(PAIR, EPOCH, List.of(new PigmentPreferenceCodec.Report(NAMES, SOURCE)), NOW);
        var reversed = new ArrayList<>(NAMES);
        Collections.reverse(reversed);
        long later = NOW + 300001;
        assertTrue(observation.observe(PAIR, EPOCH, List.of(new PigmentPreferenceCodec.Report(reversed, SOURCE)), later));
        assertEquals(SOURCE, observation.snapshot(PAIR, EPOCH).sourceTimestamp(), 0);
        assertEquals(later, observation.snapshot(PAIR, EPOCH).observedAt());
        var cmd = PigmentPreferenceCommand.parse(PigmentPreferenceCommand.create(
                observation.snapshot(PAIR, EPOCH), PAIR, EPOCH, SOURCE, reversed, Map.of("standard.blue", true), later));
        assertNotNull(PigmentPreferenceCommand.nativePayload(cmd, current(reversed, SOURCE, later), PAIR, EPOCH, later));
    }

    @Test
    public void olderConflictingAndClockRollbackReportsCannotRenewReceiptAge() {
        var observation = new PigmentPreferenceObservation();
        observation.observe(PAIR, EPOCH, List.of(new PigmentPreferenceCodec.Report(NAMES, SOURCE)), NOW);
        assertFalse(observation.observe(PAIR, EPOCH,
                List.of(new PigmentPreferenceCodec.Report(NAMES, SOURCE - 1)), NOW + 100));
        assertFalse(observation.observe(PAIR, EPOCH,
                List.of(new PigmentPreferenceCodec.Report(List.of("standard.blue"), SOURCE)), NOW + 100));
        assertFalse(observation.observe(PAIR, EPOCH,
                List.of(new PigmentPreferenceCodec.Report(NAMES, SOURCE)), NOW - 1));
        assertEquals(NOW, observation.snapshot(PAIR, EPOCH).observedAt());
        assertEquals(NAMES, observation.snapshot(PAIR, EPOCH).names());
    }

    @Test
    public void unsupportedIdentitiesAndLimitsFailBeforeQueueing() {
        for (String name : List.of("", "standard.blue:0.5", "standard.\nblue", "x".repeat(257))) {
            assertThrows(IllegalArgumentException.class, () -> command(Map.of(name, false)));
        }
        assertThrows(IllegalArgumentException.class, () -> command(Map.of()));
        var oversized = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < 1023; i++) {
            oversized.put("x".repeat(100) + i, false);
        }
        assertThrows(IllegalArgumentException.class, () -> command(oversized));
        var full = IntStream.range(0, 1023).mapToObj(i -> "native." + i).toList();
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.create(
                current(full, SOURCE, NOW), PAIR, EPOCH, SOURCE, full, Map.of("new.color", true), NOW));
    }

    @Test
    public void binaryFrameIsCanonicalAndCannotSmuggleOtherCommandsOrTrailingData() {
        String line = command(Map.of("standard.blue", true));
        assertTrue(OperationalCommandPolicy.isAllowed(line));
        for (String bad : List.of(line + "\nERASE", PigmentPreferenceCommand.PREFIX + "!", line + "AAAA")) {
            assertFalse(OperationalCommandPolicy.isAllowed(bad));
            assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.parse(bad));
        }
        byte[] raw = Base64.getDecoder().decode(line.substring(PigmentPreferenceCommand.PREFIX.length()));
        for (int offset : List.of(0, 4, raw.length - 1)) {
            var bad = raw.clone();
            bad[offset] = (byte) 127;
            String invalid = PigmentPreferenceCommand.PREFIX + Base64.getEncoder().encodeToString(bad);
            assertFalse(OperationalCommandPolicy.isAllowed(invalid));
        }
    }

    @Test
    public void nativeIdsQueueAndAckCannotClaimAppliedOrRepeatAfterSessionChange() {
        var statuses = new ArrayList<BridgeCommandCodec.Status>();
        var tracker = new OperationalRequestTracker(2, statuses::add);
        UUID epoch = tracker.newEpoch();
        var request = new BridgeCommandCodec.Request(UUID.randomUUID(), epoch, 1000, command(Map.of("standard.blue", true)));
        assertTrue(tracker.accept(request, 0, () -> true));
        tracker.idsQueued(request, IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, "native-pigment-message", -1);
        tracker.appAck(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, "native-pigment-message", 1);
        assertEquals(BridgeCommandCodec.Stage.APP_ACK_RECEIVED, statuses.get(statuses.size() - 1).stage());
        tracker.newEpoch();
        assertEquals(BridgeCommandCodec.Stage.UNKNOWN, statuses.get(statuses.size() - 1).stage());
        assertFalse(tracker.canSend(request, 2));
        assertFalse(tracker.accept(request, 2, () -> failEnqueue()));
    }

    private static boolean failEnqueue() {
        fail("Stale command must not be enqueued");
        return false;
    }

    // --- PigmentPreferenceMirrorTest ---

    private Path root() {
        return temporary.getRoot().toPath();
    }

    private PigmentPreferenceMirror seeded() throws IOException {
        var store = new PigmentPreferenceMirror(root(), PAIR);
        assertTrue(store.observe(List.of(new PigmentPreferenceCodec.Report(MIRROR_NAMES, SOURCE)),
                List.of(new PigmentPreferenceCodec.Report(AUTOMATIC, SOURCE)), NOW));
        return store;
    }

    private PigmentPreferenceCommand.Command mirrorCommand(PigmentPreferenceMirror store, UUID epoch,
                                                           Map<String, Boolean> changes, long now) {
        var current = store.snapshot(epoch);
        return PigmentPreferenceCommand.parse(PigmentPreferenceCommand.createMirror(current, PAIR, epoch,
                current.value().sourceTimestamp(), current.value().names(), changes, now));
    }

    @Test
    public void absentStoreDoesNotInventAutomaticOrGlobalColors() throws Exception {
        var store = new PigmentPreferenceMirror(root(), PAIR);
        assertNull(store.snapshot(EPOCH));
        assertFalse(store.observe(List.of(), NOW));
        assertFalse(Files.exists(root().resolve(PAIR.toString())));
    }

    @Test
    public void persistedRemoteBaselineWorksAfterIdleAndRebindsOnlyToItsOwnedPair() throws Exception {
        seeded();
        var epoch = UUID.randomUUID();
        var reopened = new PigmentPreferenceMirror(root(), PAIR);
        long later = NOW + 86400000;
        var baseline = reopened.snapshot(epoch);
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, baseline.value().origin());
        assertEquals(NOW, baseline.value().updatedAt());
        assertTrue(baseline.writable(later));
        assertNotNull(mirrorCommand(reopened, epoch, Map.of("standard.red", true), later));
        assertNull(new PigmentPreferenceMirror(root(), UUID.randomUUID()).snapshot(epoch));
    }

    @Test
    public void exactOutgoingListTimestampAndRequestPersistBeforeAnyTransportAndSurviveCrash() throws Exception {
        var store = seeded();
        UUID request = UUID.randomUUID();
        var cmd = mirrorCommand(store, EPOCH, Map.of("standard.red", true, "standard.blue", false), NOW);
        byte[] wire = store.prepare(cmd, EPOCH, request, NOW);
        var reloaded = new PigmentPreferenceMirror(root(), PAIR).snapshot(UUID.randomUUID());
        var reports = PigmentPreferenceCodec.decodeObserved(wire, NOW);
        assertEquals(1, reports.size());
        assertEquals(reloaded.value().names(), reports.get(0).names());
        assertEquals(reloaded.value().sourceTimestamp(), reports.get(0).sourceTimestamp(), 0);
        assertEquals(List.of("zeus.unknown", "standard.red"), reports.get(0).names());
        assertEquals(request, reloaded.value().request());
        assertEquals(PigmentPreferenceMirror.Origin.LOCAL, reloaded.value().origin());
        assertTrue(reloaded.writable(NOW));
    }

    @Test
    public void successiveManualWritesInOneMillisecondNeverReuseTimestampOrLosePriorChanges() throws Exception {
        var store = seeded();
        store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        double first = store.snapshot(EPOCH).value().sourceTimestamp();
        byte[] wire = store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.green", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        var report = PigmentPreferenceCodec.decodeObserved(wire, NOW).get(0);
        assertTrue(report.sourceTimestamp() > first);
        assertEquals(List.of("standard.blue", "zeus.unknown", "standard.red", "standard.green"), report.names());
    }

    @Test
    public void newerRemoteOverridesLocalButOldConflictsNeverRollItBack() throws Exception {
        var store = seeded();
        store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        var local = store.snapshot(EPOCH).value();
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("peer.old"), SOURCE)), NOW + 1));
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("peer.collision"), local.sourceTimestamp())), NOW + 1));
        assertEquals(local, store.snapshot(EPOCH).value());
        assertTrue(store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("peer.new"), SOURCE + 2)), NOW + 2000));
        assertEquals(List.of("peer.new"), store.snapshot(EPOCH).value().names());
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, store.snapshot(EPOCH).value().origin());
    }

    @Test
    public void actualExactEchoChangesProvenanceWithoutInventingANewerTimestamp() throws Exception {
        var store = seeded();
        store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        var local = store.snapshot(EPOCH).value();
        assertTrue(store.observe(List.of(new PigmentPreferenceCodec.Report(local.names(), local.sourceTimestamp())), NOW + 1));
        var echoed = store.snapshot(EPOCH).value();
        assertEquals(local.sourceTimestamp(), echoed.sourceTimestamp(), 0);
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, echoed.origin());
        assertNull(echoed.request());
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(echoed.names(), echoed.sourceTimestamp())), NOW + 2));
    }

    @Test
    public void reorderedNativeSetEchoPromotesBothListsWithoutInventingTimestampOrReplaying() throws Exception {
        var store = seeded();
        byte[] wire = store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.blue", true), NOW),
                EPOCH, UUID.randomUUID(), NOW);
        BridgeTestBytes.wipe(wire);
        var local = store.snapshot(EPOCH);
        var selected = new ArrayList<>(local.value().names());
        Collections.reverse(selected);
        var automatic = new ArrayList<>(local.automatic().names());
        Collections.reverse(automatic);
        assertTrue(store.observe(List.of(new PigmentPreferenceCodec.Report(selected, local.value().sourceTimestamp())),
                List.of(new PigmentPreferenceCodec.Report(automatic, local.automatic().sourceTimestamp())), NOW + 1));
        var echoed = new PigmentPreferenceMirror(root(), PAIR).snapshot(EPOCH);
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, echoed.value().origin());
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, echoed.automatic().origin());
        assertNull(echoed.value().request());
        assertNull(echoed.automatic().request());
        assertEquals(local.value().sourceTimestamp(), echoed.value().sourceTimestamp(), 0);
        assertEquals(local.automatic().sourceTimestamp(), echoed.automatic().sourceTimestamp(), 0);
        assertEquals(selected, echoed.value().names());
        assertEquals(automatic, echoed.automatic().names());
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(local.value().names(), local.value().sourceTimestamp())),
                List.of(new PigmentPreferenceCodec.Report(local.automatic().names(), local.automatic().sourceTimestamp())), NOW + 2));
    }

    @Test
    public void sameTimestampDifferentSetCannotPromoteLocalPreferences() throws Exception {
        var store = seeded();
        byte[] wire = store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.blue", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        BridgeTestBytes.wipe(wire);
        var local = store.snapshot(EPOCH);
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("standard.blue", "different.name"), local.value().sourceTimestamp())),
                List.of(new PigmentPreferenceCodec.Report(List.of("standard.red", "different.auto"), local.automatic().sourceTimestamp())), NOW + 1));
        assertEquals(local, store.snapshot(EPOCH));
    }

    @Test
    public void queuedDualBaselineAcceptsPermutationButRejectsDifferentMembership() throws Exception {
        var store = seeded();
        var current = store.snapshot(EPOCH);
        var selected = new ArrayList<>(MIRROR_NAMES);
        Collections.reverse(selected);
        var automatic = new ArrayList<>(AUTOMATIC);
        Collections.reverse(automatic);
        var cmd = PigmentPreferenceCommand.parse(PigmentPreferenceCommand.createMirror(current, PAIR, EPOCH,
                SOURCE, selected, SOURCE, automatic, Map.of("standard.red", true), NOW));
        var reordered = new PigmentPreferenceMirror.Snapshot(PAIR, EPOCH,
                new PigmentPreferenceMirror.Entry(selected, SOURCE, NOW, PigmentPreferenceMirror.Origin.REMOTE, null),
                new PigmentPreferenceMirror.Entry(automatic, SOURCE, NOW, PigmentPreferenceMirror.Origin.REMOTE, null));
        PigmentPreferenceCommand.requireMirror(cmd, reordered, PAIR, EPOCH, NOW);
        automatic.set(0, "different.auto");
        var conflict = new PigmentPreferenceMirror.Snapshot(PAIR, EPOCH, reordered.value(),
                new PigmentPreferenceMirror.Entry(automatic, SOURCE, NOW, PigmentPreferenceMirror.Origin.REMOTE, null));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.requireMirror(cmd, conflict, PAIR, EPOCH, NOW));
    }

    @Test
    public void deletionIsDurableAndCannotBecomeAnEmptyWriteBaseline() throws Exception {
        var store = seeded();
        assertTrue(store.observe(List.of(new PigmentPreferenceCodec.Report(null, SOURCE + 1)), NOW));
        var reloaded = new PigmentPreferenceMirror(root(), PAIR);
        assertNull(reloaded.snapshot(EPOCH).value().names());
        assertFalse(reloaded.snapshot(EPOCH).writable(NOW));
        assertThrows(IllegalArgumentException.class, () -> mirrorCommand(reloaded, EPOCH, Map.of("standard.red", true), NOW));
        assertTrue(reloaded.observe(List.of(new PigmentPreferenceCodec.Report(List.of(), SOURCE + 2)), NOW + 2000));
        assertTrue(reloaded.snapshot(EPOCH).writable(NOW + 2000));
    }

    @Test
    public void changedMirrorOrForeignPairOrEpochCannotPrepareQueuedWrite() throws Exception {
        var store = seeded();
        var cmd = mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW);
        var current = store.snapshot(EPOCH);
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.requireMirror(cmd, current, UUID.randomUUID(), EPOCH, NOW));
        assertThrows(IllegalArgumentException.class, () -> PigmentPreferenceCommand.requireMirror(cmd, current, PAIR, UUID.randomUUID(), NOW));
        store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("peer.new"), SOURCE + 1)), NOW);
        assertThrows(IllegalArgumentException.class, () -> store.prepare(cmd, EPOCH, UUID.randomUUID(), NOW));
    }

    @Test
    public void failedAtomicWriteReturnsNoWireAndRequiresValidatedReopen() throws Exception {
        var store = seeded();
        var cmd = mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW);
        var path = root().resolve(PAIR.toString()).resolve("state.bin");
        Files.delete(path);
        Files.createDirectory(path);
        assertThrows(IOException.class, () -> store.prepare(cmd, EPOCH, UUID.randomUUID(), NOW));
        assertFalse(store.available());
        assertNull(store.snapshot(EPOCH));
        assertThrows(IOException.class, () -> store.observe(List.of(new PigmentPreferenceCodec.Report(MIRROR_NAMES, SOURCE)), NOW));
        assertThrows(IOException.class, () -> new PigmentPreferenceMirror(root(), PAIR));
    }

    @Test
    public void corruptionTruncationForeignStoreAndSymlinkCannotSupplyABaseline() throws Exception {
        seeded();
        var path = root().resolve(PAIR.toString()).resolve("state.bin");
        byte[] bytes = Files.readAllBytes(path);
        UUID foreign = UUID.randomUUID();
        var copied = root().resolve(foreign.toString()).resolve("state.bin");
        Files.createDirectories(copied.getParent());
        Files.write(copied, bytes);
        assertThrows(IOException.class, () -> new PigmentPreferenceMirror(root(), foreign));
        bytes[bytes.length - 1] ^= 1;
        Files.write(path, bytes);
        assertThrows(IOException.class, () -> new PigmentPreferenceMirror(root(), PAIR));
        Files.write(path, new byte[8]);
        assertThrows(IOException.class, () -> new PigmentPreferenceMirror(root(), PAIR));
        Files.delete(path);
        Files.createSymbolicLink(path, root().resolve("missing"));
        assertThrows(IOException.class, () -> new PigmentPreferenceMirror(root(), PAIR));
    }

    @Test
    public void clockRollbackAndFutureNativeReportsCannotInventFreshness() throws Exception {
        var store = seeded();
        assertFalse(store.snapshot(EPOCH).writable(NOW - 1));
        assertThrows(IllegalArgumentException.class, () -> mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW - 1));
        assertFalse(store.observe(List.of(new PigmentPreferenceCodec.Report(List.of("future"), SOURCE + 100)), NOW));
        assertEquals(MIRROR_NAMES, store.snapshot(EPOCH).value().names());
    }

    @Test
    public void boundedIpcRetainsProvenanceAndDoesNotMutateLiveObservation() throws Exception {
        var store = seeded();
        store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        var snapshot = store.snapshot(EPOCH);
        byte[] wire = PigmentMirrorIpcCodec.encode(snapshot);
        assertEquals(snapshot, PigmentMirrorIpcCodec.decode(wire));
        assertThrows(IOException.class, () -> PigmentMirrorIpcCodec.decode(Arrays.copyOf(wire, wire.length + 1)));
        assertThrows(IOException.class, () -> PigmentMirrorIpcCodec.decode(new byte[PigmentMirrorIpcCodec.MAX_FRAME + 1]));
        var badOrigin = wire.clone();
        badOrigin[52] = 2;
        assertThrows(IOException.class, () -> PigmentMirrorIpcCodec.decode(badOrigin));
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "Watch");
        dispatcher.updateConnectionState(true, "Watch");
        try {
            dispatcher.observePigmentMirror(snapshot);
            assertEquals(snapshot, dispatcher.pigmentMirror(PAIR, EPOCH));
            assertNull(dispatcher.pigmentPreferences(PAIR, EPOCH));
            assertNull(dispatcher.pigmentMirror(PAIR, UUID.randomUUID()));
            dispatcher.updateConnectionState(false, "Watch");
            assertNull(dispatcher.pigmentMirror(PAIR, EPOCH));
        } finally {
            dispatcher.updateConnectionState(false, "Watch");
        }
    }

    @Test
    public void automaticReceiptCanPrecedeSelectedWithoutInventingAnEmptySelection() throws Exception {
        var store = new PigmentPreferenceMirror(root(), PAIR);
        assertTrue(store.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(AUTOMATIC, SOURCE)), NOW));
        assertNull(store.snapshot(EPOCH));
        var reopened = new PigmentPreferenceMirror(root(), PAIR);
        assertTrue(reopened.observe(List.of(new PigmentPreferenceCodec.Report(MIRROR_NAMES, SOURCE)), NOW));
        assertEquals(AUTOMATIC, reopened.snapshot(EPOCH).automatic().names());
        assertTrue(reopened.snapshot(EPOCH).manualWritable(NOW));
    }

    @Test
    public void legacySelectedStoreIsReadableButCannotSeedAutomaticTracking() throws Exception {
        var path = root().resolve(PAIR.toString()).resolve("state.bin");
        Files.createDirectories(path.getParent());
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(buffer)) {
            out.writeInt(0x50474d31);
            PigmentPreferenceMirror.uuid(out, PAIR);
            PigmentPreferenceMirror.writeEntry(out, new PigmentPreferenceMirror.Entry(MIRROR_NAMES, SOURCE,
                    NOW, PigmentPreferenceMirror.Origin.REMOTE, null));
        }
        byte[] body = buffer.toByteArray();
        buffer.write(MessageDigest.getInstance("SHA-256").digest(body));
        Files.write(path, buffer.toByteArray());
        var store = new PigmentPreferenceMirror(root(), PAIR);
        assertEquals(MIRROR_NAMES, store.snapshot(EPOCH).value().names());
        assertNull(store.snapshot(EPOCH).automatic());
        assertFalse(store.snapshot(EPOCH).manualWritable(NOW));
        assertThrows(IllegalArgumentException.class, () -> mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW));
        assertTrue(store.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(List.of(), SOURCE)), NOW));
        assertTrue(new PigmentPreferenceMirror(root(), PAIR).snapshot(EPOCH).manualWritable(NOW));
    }

    @Test
    public void manualAdditionAndRemovalBothLeaveAutomaticTrackingInOneDurableTransaction() throws Exception {
        var store = seeded();
        UUID request = UUID.randomUUID();
        byte[] wire = store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.red", true, "standard.blue", false), NOW), EPOCH, request, NOW);
        var snapshot = new PigmentPreferenceMirror(root(), PAIR).snapshot(EPOCH);
        assertEquals(List.of("zeus.unknown", "standard.red"), snapshot.value().names());
        assertEquals(List.of("automatic.unknown"), snapshot.automatic().names());
        assertEquals(request, snapshot.value().request());
        assertEquals(request, snapshot.automatic().request());
        assertEquals(PigmentPreferenceMirror.Origin.LOCAL, snapshot.automatic().origin());
        assertEquals(snapshot.value().sourceTimestamp(), snapshot.automatic().sourceTimestamp(), 0);
        var message = PairedSyncCodec.decodeInbound(wire);
        var keys = message.keys();
        try {
            assertEquals(2, keys.size());
            assertEquals(List.of(PigmentPreferenceCodec.KEY, PigmentPreferenceCodec.AUTO_KEY),
                    keys.stream().map(k -> k.key).collect(Collectors.toList()));
            for (var key : keys) {
                assertEquals(Boolean.TRUE, key.twoWaySync);
                assertEquals(message.timestamp, key.timestamp, 0);
            }
            assertEquals(snapshot.value().names(), PigmentPreferenceCodec.decodeObserved(wire, NOW).get(0).names());
            assertEquals(snapshot.automatic().names(), PigmentPreferenceCodec.decodeObserved(wire, NOW, PigmentPreferenceCodec.AUTO_KEY).get(0).names());
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
            BridgeTestBytes.wipe(wire);
        }
    }

    @Test
    public void automaticOnlyChangesInvalidateAnAlreadyQueuedManualBaseline() throws Exception {
        var store = seeded();
        var cmd = mirrorCommand(store, EPOCH, Map.of("standard.red", true), NOW);
        assertTrue(store.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(List.of("new.auto"), SOURCE + 1)), NOW));
        assertEquals(MIRROR_NAMES, store.snapshot(EPOCH).value().names());
        assertThrows(IllegalArgumentException.class, () -> store.prepare(cmd, EPOCH, UUID.randomUUID(), NOW));
    }

    @Test
    public void automaticDeletionDisablesManualWritesButPreservesVisiblePalette() throws Exception {
        var store = seeded();
        store.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(null, SOURCE + 1)), NOW);
        var reopened = new PigmentPreferenceMirror(root(), PAIR);
        assertEquals(MIRROR_NAMES, reopened.snapshot(EPOCH).value().names());
        assertFalse(reopened.snapshot(EPOCH).manualWritable(NOW));
        assertThrows(IllegalArgumentException.class, () -> mirrorCommand(reopened, EPOCH, Map.of("standard.red", true), NOW));
        reopened.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(List.of(), SOURCE + 2)), NOW + 2000);
        assertTrue(reopened.snapshot(EPOCH).manualWritable(NOW + 2000));
    }

    @Test
    public void unchangedVisibleChoiceStillRemovesAutomaticOwnership() throws Exception {
        var store = seeded();
        store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.blue", true), NOW), EPOCH, UUID.randomUUID(), NOW);
        assertEquals(MIRROR_NAMES, store.snapshot(EPOCH).value().names());
        assertEquals(List.of("standard.red", "automatic.unknown"), store.snapshot(EPOCH).automatic().names());
    }

    @Test
    public void timestampAdvancesPastTheNewerOfBothListsAndBothExactEchoesPromoteProvenance() throws Exception {
        var store = seeded();
        store.observe(List.of(), List.of(new PigmentPreferenceCodec.Report(AUTOMATIC, SOURCE + 2)), NOW + 2000);
        byte[] wire = store.prepare(mirrorCommand(store, EPOCH, Map.of("standard.blue", false), NOW + 2000), EPOCH, UUID.randomUUID(), NOW + 2000);
        var local = store.snapshot(EPOCH);
        assertTrue(local.value().sourceTimestamp() > SOURCE + 2);
        assertTrue(store.observe(PigmentPreferenceCodec.decodeObserved(wire, NOW + 2000),
                PigmentPreferenceCodec.decodeObserved(wire, NOW + 2000, PigmentPreferenceCodec.AUTO_KEY), NOW + 2001));
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, store.snapshot(EPOCH).value().origin());
        assertEquals(PigmentPreferenceMirror.Origin.REMOTE, store.snapshot(EPOCH).automatic().origin());
        assertNull(store.snapshot(EPOCH).automatic().request());
    }

    @Test
    public void automaticIpcRegressionCannotDiscardAnOwnedNewerValue() throws Exception {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var snapshot = seeded().snapshot(EPOCH);
        dispatcher.updateConnectionState(false, "Watch");
        dispatcher.updateConnectionState(true, "Watch");
        try {
            dispatcher.observePigmentMirror(snapshot);
            dispatcher.observePigmentMirror(new PigmentPreferenceMirror.Snapshot(PAIR, EPOCH, snapshot.value()));
            assertEquals(snapshot, dispatcher.pigmentMirror(PAIR, EPOCH));
            var older = new PigmentPreferenceMirror.Entry(List.of(), SOURCE - 1, NOW, PigmentPreferenceMirror.Origin.REMOTE, null);
            dispatcher.observePigmentMirror(new PigmentPreferenceMirror.Snapshot(PAIR, EPOCH, snapshot.value(), older));
            assertEquals(snapshot, dispatcher.pigmentMirror(PAIR, EPOCH));
        } finally {
            dispatcher.updateConnectionState(false, "Watch");
        }
    }

    @Test
    public void legacySingleListCommandCannotBypassTheManualAutomaticBaselineGate() throws Exception {
        var store = seeded();
        var full = mirrorCommand(store, EPOCH, Map.of("standard.blue", false), NOW);
        var legacy = new PigmentPreferenceCommand.Command(full.pair(), full.sourceTimestamp(), full.baselineHash(), full.changes());
        assertThrows(IllegalArgumentException.class, () -> store.prepare(legacy, EPOCH, UUID.randomUUID(), NOW));
        assertEquals(AUTOMATIC, new PigmentPreferenceMirror(root(), PAIR).snapshot(EPOCH).automatic().names());
    }

    // --- PigmentPreferenceOwnerPolicyTest ---

    @Test
    public void setupReceiptStartsOnlyAfterAuthenticatedIsPairedCommit() {
        for (var state : PairingSessionRecord.DurableState.values()) {
            UUID expected = state.wireValue() >= PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED.wireValue() ? PAIR : null;
            assertEquals(expected, PigmentPreferenceOwnerPolicy.owner(PAIR, state, true, null, true));
            assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, state, false, null, true));
            assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, state, true, null, false));
        }
        assertNull(PigmentPreferenceOwnerPolicy.owner((PairingSessionRecord) null, null, true));
        assertNull(PigmentPreferenceOwnerPolicy.owner(null, PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED, true, null, true));
        assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, null, true, null, true));
    }

    @Test
    public void operationalReceiptStillRequiresTheSameActivatedGeneration() {
        var paired = PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED;
        var activated = PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED;
        assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, paired, true, PAIR.toString(), true));
        assertEquals(PAIR, PigmentPreferenceOwnerPolicy.owner(PAIR, activated, true, PAIR.toString(), true));
        assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, activated, true, UUID.randomUUID().toString(), true));
        assertNull(PigmentPreferenceOwnerPolicy.owner(PAIR, activated, true, "invalid", true));
    }

    @Test
    public void firstSetupNpsValueSurvivesHandoffAndDoesNotSeedAnotherPair() throws Exception {
        var root = Files.createTempDirectory("paired-pigments-setup");
        var owner = PigmentPreferenceOwnerPolicy.owner(PAIR, PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED,
                true, null, true);
        byte[] value = BinaryPropertyListCodec.encodeStringArray(List.of("unknown.setupColor", "standard.blue"));
        var key = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY, value, true, 812945799.0);
        var message = new PairedSyncCodec.UserDefaultsMessage(812945799.0, PigmentPreferenceCodec.DOMAIN, List.of(key), false);
        byte[] wire = PairedSyncCodec.encode(message);
        try {
            var store = new PigmentPreferenceMirror(root, owner);
            assertTrue(store.observe(PigmentPreferenceCodec.decodeObserved(wire, NOW), NOW));
            UUID readyEpoch = UUID.randomUUID();
            var handoff = new PigmentPreferenceMirror(root, PAIR).snapshot(readyEpoch);
            assertEquals(PAIR, handoff.pair());
            assertEquals(readyEpoch, handoff.epoch());
            assertEquals(List.of("unknown.setupColor", "standard.blue"), handoff.value().names());
            assertEquals(PigmentPreferenceMirror.Origin.REMOTE, handoff.value().origin());
            assertNull(handoff.value().request());
            assertNull(new PigmentPreferenceMirror(root, UUID.randomUUID()).snapshot(readyEpoch));
        } finally {
            BridgeTestBytes.wipeAll(value, wire);
            message.destroy();
            key.destroy();
            try (var files = Files.walk(root)) {
                for (var path : files.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                    Files.delete(path);
                }
            }
        }
    }

    @Test
    public void setupCapturesBothNativeKeysThroughTheVerifiedNpsEnvelopeBeforeReady() throws Exception {
        var root = Files.createTempDirectory("paired-dual-pigments-setup");
        var selected = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY,
                BinaryPropertyListCodec.encodeStringArray(List.of("unknown.selected")), true, 812945799.0);
        var automatic = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                BinaryPropertyListCodec.encodeStringArray(List.of("unknown.automatic")), true, 812945798.0);
        var message = new PairedSyncCodec.UserDefaultsMessage(812945799.0, PigmentPreferenceCodec.DOMAIN, List.of(selected, automatic), false);
        byte[] wire = PairedSyncCodec.encode(message);
        try {
            for (String route : List.of(PairedSyncCodec.PREFERRED_SERVICE, PairedSyncCodec.FALLBACK_SERVICE)) {
                assertTrue(PigmentPreferenceCodec.isObservationEnvelope(route, 0, false));
                var owner = PigmentPreferenceOwnerPolicy.owner(PAIR, PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED,
                        true, null, true);
                var store = new PigmentPreferenceMirror(root, owner);
                store.observe(PigmentPreferenceCodec.decodeObserved(wire, NOW),
                        PigmentPreferenceCodec.decodeObserved(wire, NOW, PigmentPreferenceCodec.AUTO_KEY), NOW);
                UUID epoch = UUID.randomUUID();
                var ready = PigmentMirrorIpcCodec.decode(PigmentMirrorIpcCodec.encode(new PigmentPreferenceMirror(root, owner).snapshot(epoch)));
                assertEquals(List.of("unknown.selected"), ready.value().names());
                assertEquals(List.of("unknown.automatic"), ready.automatic().names());
                assertEquals(812945798.0, ready.automatic().sourceTimestamp(), 0);
                assertTrue(ready.manualWritable(NOW));
                assertNull(new PigmentPreferenceMirror(root, UUID.randomUUID()).snapshot(epoch));
            }
        } finally {
            BridgeTestBytes.wipe(wire);
            message.destroy();
            selected.destroy();
            automatic.destroy();
            try (var files = Files.walk(root)) {
                for (var path : files.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                    Files.delete(path);
                }
            }
        }
    }
}
