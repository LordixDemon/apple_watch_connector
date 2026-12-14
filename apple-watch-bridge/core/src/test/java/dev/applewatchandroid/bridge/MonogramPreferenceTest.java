package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class MonogramPreferenceTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final double STAMP = NOW / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
    private static final UUID PAIR = UUID.randomUUID();
    private static final UUID EPOCH = UUID.randomUUID();

    private static final UUID MIRROR_PAIR = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID MIRROR_EPOCH = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final long MIRROR_NOW = 1791253000000L;
    private static final double MIRROR_SOURCE = MIRROR_NOW / 1000.0 - 978307200 - 1;

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // --- MonogramPreferenceTest ---

    static byte[] frame(String domain, String key, byte[] value, Double stamp) {
        var item = new PairedSyncCodec.UserDefaultsKey(key, value, true, stamp);
        var message = new PairedSyncCodec.UserDefaultsMessage(STAMP, domain, List.of(item), false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            message.destroy();
            item.destroy();
        }
    }

    private static byte[] textFrame(String text, Double stamp) {
        return frame(MonogramPreferenceCodec.DOMAIN, MonogramPreferenceCodec.KEY,
                text == null ? null : BinaryPropertyListCodec.encodeStringRoot(text), stamp);
    }

    @Test
    public void independentBinaryPlistStringRootsMatchAppleRepresentation() {
        String[] text = {"AB", "É", "你好", "𐐀"};
        String[] base64 = {
                "YnBsaXN0MDBSQUIIAAAAAAAAAQEAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAs=",
                "YnBsaXN0MDBhAMkIAAAAAAAAAQEAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAs=",
                "YnBsaXN0MDBiT2BZfQgAAAAAAAABAQAAAAAAAAABAAAAAAAAAAAAAAAAAAAADQ==",
                "YnBsaXN0MDBi2AHcAAgAAAAAAAABAQAAAAAAAAABAAAAAAAAAAAAAAAAAAAADQ=="};
        for (int i = 0; i < text.length; i++) {
            byte[] bytes = Base64.getDecoder().decode(base64[i]);
            assertEquals(text[i], BinaryPropertyListCodec.decodeStringRoot(bytes));
            assertArrayEquals(bytes, BinaryPropertyListCodec.encodeStringRoot(text[i]));
            assertThrows(IllegalArgumentException.class,
                    () -> BinaryPropertyListCodec.decodeBoolean(bytes));
        }
        assertThrows(IllegalArgumentException.class,
                () -> BinaryPropertyListCodec.decodeStringRoot(BinaryPropertyListCodec.encodeBoolean(false)));
    }

    @Test
    public void nativeTextDeletionAndMalformedReportsStayDistinct() {
        assertEquals("AB", MonogramPreferenceCodec.decodeObserved(textFrame("AB", null), NOW).get(0).text());
        assertNull(MonogramPreferenceCodec.decodeObserved(textFrame(null, STAMP), NOW).get(0).text());
        for (String bad : List.of("", "ABCDEF", "😀", "1️⃣", "©︎")) {
            assertTrue(MonogramPreferenceCodec.decodeObserved(textFrame(bad, STAMP), NOW).isEmpty());
        }
        assertTrue(MonogramPreferenceCodec.decodeObserved(textFrame("AB", STAMP + 6), NOW).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> textFrame("AB", Double.NaN));
        assertTrue(MonogramPreferenceCodec.decodeObserved(frame("foreign", MonogramPreferenceCodec.KEY,
                BinaryPropertyListCodec.encodeStringRoot("AB"), STAMP), NOW).isEmpty());
        assertTrue(MonogramPreferenceCodec.decodeObserved(frame(MonogramPreferenceCodec.DOMAIN, "CustomMonogram",
                BinaryPropertyListCodec.encodeStringRoot("AB"), STAMP), NOW).isEmpty());
    }

    @Test
    public void allNativeCharacterSetObservationsMatchJavaValidation() throws Exception {
        String json = BridgeTestResources.readString("native-monogram-rules-70.json");
        var matcher = Pattern.compile("\\[(\\d+),(\\d+)\\]").matcher(json);
        var nativeEmoji = new BitSet(0x110000);
        int ranges = 0;
        int checked = 0;
        while (matcher.find()) {
            nativeEmoji.set(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)) + 1);
            ranges++;
        }
        assertEquals(157, ranges);
        assertEquals(1431, nativeEmoji.cardinality());
        for (int scalar = 0; scalar < 0x110000; scalar++) {
            if (scalar >= 0xd800 && scalar <= 0xdfff) {
                continue;
            }
            String text = new String(Character.toChars(scalar));
            if (NativeMonogramTextRules.valid(text) == nativeEmoji.get(scalar)) {
                fail("Native scalar mismatch: " + scalar);
            }
            checked++;
        }
        assertEquals(1112064, checked);
        assertFalse(NativeMonogramTextRules.valid("\ud800"));
        assertFalse(NativeMonogramTextRules.valid("ééé"));
        assertTrue(NativeMonogramTextRules.valid("AB CD"));
    }

    @Test
    public void onlyOwnedTypeZeroReportsEstablishTextAndSourceOrdering() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "test");
        dispatcher.updateConnectionState(true, "test");
        try {
            byte[] payload = textFrame("AB", STAMP);
            for (String service : List.of(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, PairedSyncCodec.PREFERRED_SERVICE, "unrelated")) {
                for (int type : new int[]{0, 2}) {
                    for (boolean response : new boolean[]{false, true}) {
                        dispatcher.updateConnectionState(false, "test");
                        dispatcher.updateConnectionState(true, "test");
                        try (var event = new BridgeApplicationEventCodec.Event(service, type, response, payload)) {
                            dispatcher.observeNativePreferences(event, PAIR, EPOCH, NOW);
                        }
                        assertEquals(type == 0 && !response && !service.equals("unrelated"),
                                dispatcher.monogramPreferences(PAIR, EPOCH) != null);
                    }
                }
            }
            var observation = new MonogramPreferenceObservation();
            assertTrue(observation.observe(PAIR, EPOCH, List.of(new MonogramPreferenceCodec.Report("AB", STAMP)), NOW));
            assertFalse(observation.observe(PAIR, EPOCH, List.of(new MonogramPreferenceCodec.Report("CD", STAMP)), NOW + 1));
            assertFalse(observation.observe(PAIR, EPOCH, List.of(new MonogramPreferenceCodec.Report("CD", STAMP - 1)), NOW + 2));
            assertTrue(observation.observe(PAIR, EPOCH, List.of(new MonogramPreferenceCodec.Report(null, STAMP + 1)), NOW + 1000));
            assertNull(observation.snapshot(PAIR, EPOCH).text());
            assertNull(observation.snapshot(PAIR, UUID.randomUUID()));
            observation.observe(PAIR, UUID.randomUUID(), List.of(), NOW + 2000);
            assertNull(observation.snapshot(PAIR, EPOCH));
        } finally {
            dispatcher.updateConnectionState(false, "test");
        }
        assertNull(dispatcher.monogramPreferences(PAIR, EPOCH));
    }

    @Test
    public void oldUnscopedCustomTextCannotReplayIntoAnotherPair() throws Exception {
        var file = Files.createTempFile("monogram-cache", ".bin").toFile();
        PairedSyncPreferenceStore.setStoreFileForTesting(file);
        var key = new PairedSyncCodec.UserDefaultsKey(MonogramPreferenceCodec.KEY,
                BinaryPropertyListCodec.encodeStringRoot("AB"), true, STAMP);
        var other = new PairedSyncCodec.UserDefaultsKey("unrelated", BinaryPropertyListCodec.encodeBoolean(true), true, STAMP);
        var message = new PairedSyncCodec.UserDefaultsMessage(STAMP, MonogramPreferenceCodec.DOMAIN, List.of(key, other), false);
        try {
            PairedSyncPreferenceStore.merge(message);
            var payloads = PairedSyncPreferenceStore.twoWayPayloads();
            assertEquals(1, payloads.size());
            var restored = PairedSyncCodec.decodeInbound(payloads.get(0));
            var keys = restored.keys();
            try {
                assertEquals(1, keys.size());
                assertEquals("unrelated", keys.get(0).key);
            } finally {
                keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
                restored.destroy();
            }
        } finally {
            message.destroy();
            key.destroy();
            other.destroy();
            PairedSyncPreferenceStore.setStoreFileForTesting(null);
            Files.deleteIfExists(file.toPath());
        }
    }

    // --- MonogramPreferenceMirrorTest ---

    private Path root() {
        return temporary.getRoot().toPath();
    }

    private MonogramPreferenceMirror store() throws IOException {
        return new MonogramPreferenceMirror(root(), MIRROR_PAIR);
    }

    private MonogramPreferenceMirror seeded() throws IOException {
        var result = store();
        result.observe(List.of(new MonogramPreferenceCodec.Report("OLD", MIRROR_SOURCE)), MIRROR_NOW);
        return result;
    }

    private MonogramPreferenceCommand.Command command(MonogramPreferenceMirror store, String text) {
        var snapshot = store.snapshot(MIRROR_EPOCH);
        return MonogramPreferenceCommand.parse(
                MonogramPreferenceCommand.create(snapshot, MIRROR_PAIR, MIRROR_EPOCH, snapshot.revision(), text, MIRROR_NOW));
    }

    @Test
    public void unknownIsDistinctFromObservedDeletionAndAllowsOnlyManualCreation() throws Exception {
        var value = store();
        var unknown = value.snapshot(MIRROR_EPOCH);
        assertNull(unknown.value());
        assertTrue(unknown.writable(MIRROR_NOW));
        assertFalse(unknown.writable(1));
        assertFalse(Files.exists(root().resolve(MIRROR_PAIR.toString())));
        value.observe(List.of(new MonogramPreferenceCodec.Report(null, MIRROR_SOURCE)), MIRROR_NOW);
        var deleted = store().snapshot(MIRROR_EPOCH);
        assertNotNull(deleted.value());
        assertNull(deleted.value().text());
        assertNotEquals(unknown.revision(), deleted.revision());
        assertTrue(deleted.writable(MIRROR_NOW));
    }

    @Test
    public void manualNativePayloadPersistsBeforeReturningWireWithoutClaimingApplication() throws Exception {
        var value = seeded();
        var request = UUID.randomUUID();
        byte[] wire = value.prepare(command(value, "É"), MIRROR_EPOCH, request, MIRROR_NOW);
        var pending = store().snapshot(UUID.randomUUID()).value();
        assertEquals("É", pending.text());
        assertEquals(request, pending.request());
        assertEquals(MonogramPreferenceMirror.Origin.LOCAL, pending.origin());
        try (var envelope = NtkPreferenceEnvelope.decode(wire, MIRROR_NOW)) {
            assertTrue(envelope.nativeDomain());
            assertEquals(1, envelope.keys.size());
            assertEquals("customMonogram", envelope.keys.get(0).key);
        }
        var report = MonogramPreferenceCodec.decodeObserved(wire, MIRROR_NOW).get(0);
        assertEquals(pending.text(), report.text());
        assertEquals(pending.sourceTimestamp(), report.sourceTimestamp(), 0);
        BridgeTestBytes.wipe(wire);
    }

    @Test
    public void sameMillisecondManualWritesAdvanceTheirClockAndInvalidateQueuedBaseline() throws Exception {
        var value = seeded();
        var first = command(value, "ONE");
        value.prepare(first, MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW);
        double stamp = value.snapshot(MIRROR_EPOCH).value().sourceTimestamp();
        assertThrows(IllegalArgumentException.class, () -> value.prepare(first, MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW));
        value.prepare(command(value, "TWO"), MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW);
        assertTrue(value.snapshot(MIRROR_EPOCH).value().sourceTimestamp() > stamp);
    }

    @Test
    public void onlyExactNativeEchoPromotesLocalAndOlderConflictsCannotRollback() throws Exception {
        var value = seeded();
        value.prepare(command(value, "NEW"), MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW);
        var local = value.snapshot(MIRROR_EPOCH).value();
        assertFalse(value.observe(List.of(new MonogramPreferenceCodec.Report("BAD", local.sourceTimestamp())), MIRROR_NOW + 1));
        assertFalse(value.observe(List.of(new MonogramPreferenceCodec.Report("OLD", MIRROR_SOURCE)), MIRROR_NOW + 1));
        assertTrue(value.observe(List.of(new MonogramPreferenceCodec.Report("NEW", local.sourceTimestamp())), MIRROR_NOW + 1));
        var remote = store().snapshot(MIRROR_EPOCH).value();
        assertEquals(MonogramPreferenceMirror.Origin.REMOTE, remote.origin());
        assertNull(remote.request());
        assertEquals(local.sourceTimestamp(), remote.sourceTimestamp(), 0);
        assertFalse(value.observe(List.of(new MonogramPreferenceCodec.Report("NEW", remote.sourceTimestamp())), MIRROR_NOW + 2));
    }

    @Test
    public void foreignPairEpochRevisionClockAndFutureObservationAreRejected() throws Exception {
        var value = seeded();
        var snapshot = value.snapshot(MIRROR_EPOCH);
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.create(snapshot, UUID.randomUUID(), MIRROR_EPOCH, snapshot.revision(), "X", MIRROR_NOW));
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.create(snapshot, MIRROR_PAIR, UUID.randomUUID(), snapshot.revision(), "X", MIRROR_NOW));
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.create(snapshot, MIRROR_PAIR, MIRROR_EPOCH, "0".repeat(64), "X", MIRROR_NOW));
        assertFalse(snapshot.writable(MIRROR_NOW - 1));
        assertFalse(value.observe(List.of(new MonogramPreferenceCodec.Report("FUT", MIRROR_SOURCE + 20)), MIRROR_NOW));
        assertEquals(snapshot, value.snapshot(MIRROR_EPOCH));
        assertThrows(IllegalArgumentException.class, () -> value.prepare(command(value, "X"), UUID.randomUUID(), UUID.randomUUID(), MIRROR_NOW));
    }

    @Test
    public void corruptionForeignCopyAndFailedAtomicWriteRequireValidatedReopen() throws Exception {
        var value = seeded();
        var path = root().resolve(MIRROR_PAIR.toString()).resolve("state.bin");
        byte[] bytes = Files.readAllBytes(path);
        UUID other = UUID.randomUUID();
        var foreign = root().resolve(other.toString()).resolve("state.bin");
        Files.createDirectories(foreign.getParent());
        Files.write(foreign, bytes);
        assertThrows(IOException.class, () -> new MonogramPreferenceMirror(root(), other));
        bytes[bytes.length - 1] ^= 1;
        Files.write(path, bytes);
        assertThrows(IOException.class, this::store);
        Files.delete(path);
        Files.createDirectory(path);
        assertThrows(IOException.class, () -> value.prepare(command(value, "X"), MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW));
        assertFalse(value.available());
        assertThrows(IllegalStateException.class, () -> value.snapshot(MIRROR_EPOCH));
        assertThrows(IOException.class, this::store);
    }

    @Test
    public void ipcPreservesUnknownDeletedAndLocalButRejectsTrailingOrMalformedFrames() throws Exception {
        var value = store();
        assertEquals(value.snapshot(MIRROR_EPOCH), MonogramMirrorIpcCodec.decode(MonogramMirrorIpcCodec.encode(value.snapshot(MIRROR_EPOCH))));
        value.observe(List.of(new MonogramPreferenceCodec.Report(null, MIRROR_SOURCE)), MIRROR_NOW);
        assertEquals(value.snapshot(MIRROR_EPOCH), MonogramMirrorIpcCodec.decode(MonogramMirrorIpcCodec.encode(value.snapshot(MIRROR_EPOCH))));
        value.prepare(command(value, "X"), MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW);
        byte[] bytes = MonogramMirrorIpcCodec.encode(value.snapshot(MIRROR_EPOCH));
        assertEquals(value.snapshot(MIRROR_EPOCH), MonogramMirrorIpcCodec.decode(bytes));
        assertThrows(IOException.class, () -> MonogramMirrorIpcCodec.decode(Arrays.copyOf(bytes, bytes.length + 1)));
        assertThrows(IOException.class, () -> MonogramMirrorIpcCodec.decode(new byte[257]));
        assertThrows(IOException.class, () -> MonogramMirrorIpcCodec.decode(new byte[0]));
    }

    @Test
    public void commandRejectsEmptyEmojiOversizedUnpaddedAndTrailingFrames() throws Exception {
        var value = store();
        for (String text : List.of("", "😀", "ABCDEF", "\ud800")) {
            assertThrows(IllegalArgumentException.class, () -> command(value, text));
        }
        var snapshot = value.snapshot(MIRROR_EPOCH);
        String line = MonogramPreferenceCommand.create(snapshot, MIRROR_PAIR, MIRROR_EPOCH, snapshot.revision(), "X", MIRROR_NOW);
        assertTrue(OperationalCommandPolicy.isAllowed(line));
        assertFalse(OperationalCommandPolicy.isAllowed(line + "\nPING_WATCH"));
        assertFalse(OperationalCommandPolicy.isAllowed(MonogramPreferenceCommand.PREFIX + "broken"));
        byte[] bytes = Base64.getDecoder().decode(line.substring(MonogramPreferenceCommand.PREFIX.length()));
        String trailing = MonogramPreferenceCommand.PREFIX + Base64.getEncoder().encodeToString(Arrays.copyOf(bytes, bytes.length + 1));
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.parse(trailing));
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.parse(line + "="));
        assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCommand.parse(MonogramPreferenceCommand.PREFIX + "A".repeat(400)));
    }

    @Test
    public void dispatcherScopesMirrorAndNeverPublishesLocalAsNativeReceipt() throws Exception {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "test");
        var value = seeded();
        value.prepare(command(value, "X"), MIRROR_EPOCH, UUID.randomUUID(), MIRROR_NOW);
        var local = value.snapshot(MIRROR_EPOCH);
        dispatcher.observeMonogramMirror(local);
        assertNull(dispatcher.monogramMirror(MIRROR_PAIR, MIRROR_EPOCH));
        dispatcher.updateConnectionState(true, "test");
        try {
            dispatcher.observeMonogramMirror(local);
            assertEquals(local, dispatcher.monogramMirror(MIRROR_PAIR, MIRROR_EPOCH));
            assertNull(dispatcher.monogramPreferences(MIRROR_PAIR, MIRROR_EPOCH));
            assertNull(dispatcher.monogramMirror(UUID.randomUUID(), MIRROR_EPOCH));
            assertNull(dispatcher.monogramMirror(MIRROR_PAIR, UUID.randomUUID()));
            value.observe(List.of(new MonogramPreferenceCodec.Report("X", local.value().sourceTimestamp())), MIRROR_NOW + 1);
            var remote = value.snapshot(MIRROR_EPOCH);
            dispatcher.observeMonogramMirror(remote);
            dispatcher.observeMonogramMirror(local); // delayed publication cannot undo provenance.
            assertEquals(remote, dispatcher.monogramMirror(MIRROR_PAIR, MIRROR_EPOCH));
        } finally {
            dispatcher.updateConnectionState(false, "test");
        }
        assertNull(dispatcher.monogramMirror(MIRROR_PAIR, MIRROR_EPOCH));
    }
}
