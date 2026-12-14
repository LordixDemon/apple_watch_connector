package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class HealthStoresAndJournalTest {

    @Rule
    public final TemporaryFolder directory = new TemporaryFolder();

    // --- HealthChangesSessionStoreTest ---

    private static final UUID CHANGES_PAIR = UUID.randomUUID();
    private static final UUID CHANGES_LOCAL = UUID.randomUUID();
    private static final UUID CHANGES_PEER = UUID.randomUUID();
    private static final UUID CHANGES_REGISTRY = UUID.randomUUID();
    private static final UUID CHANGES_HEALTH = UUID.randomUUID();

    private static HealthSyncStateStore.State changesProfile() {
        return new HealthSyncStateStore.State(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, CHANGES_REGISTRY, 17, CHANGES_REGISTRY, CHANGES_HEALTH,
                HealthSyncStateStore.sourceFor(CHANGES_REGISTRY), 3,
                HealthSyncStateStore.Phase.REMOTE_FINISHED, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, 60000);
    }

    private static HealthChangesSessionStore.State preparedChanges(HealthChangesSessionStore store, HealthSyncStateStore.State profile) throws Exception {
        return store.prepare(profile, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 800000000.125, 60000);
    }

    private static NativeHealthChangesCodec.Node status(int code) {
        return NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.STATUS, new byte[]{8, (byte) code});
    }

    @Test
    public void mustHaveAcceptedRestoreAndCannotRepeatAcrossEpochsOrProcessRestart() throws Exception {
        Path root = Files.createTempDirectory("changes-once");
        var store = new HealthChangesSessionStore(root);
        var profile = changesProfile();
        assertThrows(IllegalStateException.class, () -> preparedChanges(store, profile.phase(HealthSyncStateStore.Phase.REMOTE_STARTED)));
        assertNull(store.read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, profile.identity()));
        var state = preparedChanges(store, profile);
        var reloaded = new HealthChangesSessionStore(root);
        assertEquals(state, reloaded.read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, profile.identity()));
        assertThrows(IllegalStateException.class, () -> preparedChanges(reloaded, profile));
        assertEquals(state, reloaded.read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, profile.identity()));
    }

    @Test
    public void ackNeverAcceptsNativeStatusAndTerminalStatusCannotBeDowngraded() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-ack"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        assertEquals(state, store.receipt(profile, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.APP_ACK_RECEIVED)));
        var queued = store.receipt(profile, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.IDS_QUEUED));
        assertEquals(HealthChangesSessionStore.Phase.IDS_QUEUED, queued.phase());
        try (var status = status(1)) {
            var received = store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status);
            assertEquals(HealthChangesSessionStore.Phase.REMOTE_STATUS, received.phase());
            assertEquals(Integer.valueOf(1), received.remoteCode());
            assertEquals(received, store.receipt(profile, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.IDS_QUEUED)));
            assertEquals(received, store.end(profile, state.epoch(), state.message(), 100000, false));
            assertEquals(received, store.end(profile, state.epoch(), null, 100, true));
            assertThrows(IllegalStateException.class, () -> preparedChanges(store, profile));
        }
    }

    @Test
    public void responseScopeAndDeadlineMustMatchBeforeAnyStateChange() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-scope"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        try (var status = status(1)) {
            assertEquals(state, store.response(profile, UUID.randomUUID(), state.message(), 100, profile.identity(), status));
            assertEquals(state, store.response(profile, state.epoch(), UUID.randomUUID(), 100, profile.identity(), status));
            assertEquals(state, store.response(profile, state.epoch(), null, 100, profile.identity(), status));
            for (var wrong : List.of(new NativeHealthSyncCodec.Identity(16, CHANGES_REGISTRY, CHANGES_HEALTH),
                    new NativeHealthSyncCodec.Identity(17, UUID.randomUUID(), CHANGES_HEALTH), new NativeHealthSyncCodec.Identity(17, CHANGES_REGISTRY, UUID.randomUUID()))) {
                assertEquals(state, store.response(profile, state.epoch(), state.message(), 100, wrong, status));
            }
            assertThrows(IllegalArgumentException.class, () -> store.response(profile, state.epoch(), state.message(), -1, profile.identity(), status));
            assertEquals(HealthChangesSessionStore.Phase.EXPIRED, store.response(profile, state.epoch(), state.message(), 60000, profile.identity(), status).phase());
            assertEquals(HealthChangesSessionStore.Phase.EXPIRED, store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status).phase());
        }
    }

    @Test
    public void everyKnownRemoteCodeIsObservationOnlyIncludingObliterateAndResend() throws Exception {
        for (int code = 0; code <= 6; code++) {
            Path root = Files.createTempDirectory("changes-status");
            var store = new HealthChangesSessionStore(root);
            var profile = changesProfile();
            var state = preparedChanges(store, profile);
            try (var status = status(code)) {
                var observed = store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status);
                assertEquals(Integer.valueOf(code), observed.remoteCode());
                assertEquals(profile.identity(), observed.identity());
                assertEquals(observed, new HealthChangesSessionStore(root).read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, profile.identity()));
            }
        }
    }

    @Test
    public void absentUnknownAndFutureStatusCannotClaimAcceptance() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-future"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        assertEquals(state, store.response(profile, state.epoch(), state.message(), 100, profile.identity(), null));
        for (byte[] bytes : List.of(new byte[0], new byte[]{8, 7}, new byte[]{8, 1, 24, 1})) {
            try (var status = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.STATUS, bytes)) {
                assertEquals(state, store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status));
            }
        }
    }

    @Test
    public void anchorsOnlyCountAsReportedMetadataNotAppliedData() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-reported"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        // Native anchor with a full-width integer, preserved solely in the original encrypted inbox in production.
        byte[] encoded = {8, 1, 18, 7, 8, 2, 16, (byte) 0x80, (byte) 0x80, (byte) 0x80, 1};
        try (var status = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.STATUS, encoded)) {
            var observed = store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status);
            assertEquals(1, observed.reportedAnchors());
            assertEquals(profile.identity(), observed.identity());
        }
    }

    @Test
    public void disconnectedOrFailedRequestsRemainUnknownWithoutAutomaticRetry() throws Exception {
        for (boolean disconnect : List.of(false, true)) {
            var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-unknown"));
            var profile = changesProfile();
            var state = preparedChanges(store, profile);
            assertEquals(state, store.end(profile, UUID.randomUUID(), null, 100, true));
            var ended = disconnect ? store.end(profile, state.epoch(), null, 100, true)
                    : store.receipt(profile, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.FAILED));
            assertEquals(HealthChangesSessionStore.Phase.UNKNOWN, ended.phase());
            try (var status = status(1)) {
                assertEquals(ended, store.response(profile, state.epoch(), state.message(), 100, profile.identity(), status));
            }
            assertThrows(IllegalStateException.class, () -> preparedChanges(store, profile));
        }
    }

    @Test
    public void staleExpiryTaskCannotExpireAnotherMessageOrAdvanceFinishedState() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-expiry"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        assertEquals(state, store.end(profile, state.epoch(), UUID.randomUUID(), 100000, false));
        assertEquals(state, store.end(profile, state.epoch(), state.message(), 59999, false));
        assertEquals(HealthChangesSessionStore.Phase.EXPIRED, store.end(profile, state.epoch(), state.message(), 60000, false).phase());
    }

    @Test
    public void corruptionOwnershipSymlinksAndTruncationRefuseRegeneration() throws Exception {
        for (int kind = 0; kind < 4; kind++) {
            Path root = Files.createTempDirectory("changes-corrupt");
            Path file = root.resolve(CHANGES_PAIR + ".changes");
            var store = new HealthChangesSessionStore(root);
            var profile = changesProfile();
            preparedChanges(store, profile);
            assertThrows(IOException.class, () -> store.read(CHANGES_PAIR, UUID.randomUUID(), CHANGES_PEER, profile.identity()));
            assertThrows(IOException.class, () -> store.read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, new NativeHealthSyncCodec.Identity(17, CHANGES_REGISTRY, UUID.randomUUID())));
            byte[] data = Files.readAllBytes(file);
            if (kind == 0) {
                data[20] ^= 1;
                Files.write(file, data);
            }
            if (kind == 1) {
                Files.write(file, new byte[513]);
            }
            if (kind == 2) {
                Path saved = root.resolve("original");
                Files.move(file, saved);
                Files.createSymbolicLink(file, saved);
            }
            if (kind == 3) {
                Files.write(file, new byte[31]);
            }
            assertThrows(IOException.class, () -> preparedChanges(store, profile));
        }
    }

    @Test
    public void nativePullWireMatchesExactFinalSessionAndDoesNotAcknowledgeOrDeleteAnything() throws Exception {
        var store = new HealthChangesSessionStore(Files.createTempDirectory("changes-wire"));
        var profile = changesProfile();
        var state = preparedChanges(store, profile);
        byte[] wire = NativeHealthInitialChangesCodec.encode(state);
        assertEquals(2, wire[0]);
        assertEquals(0, wire[1]);
        assertEquals(0, wire[2]);
        try (var frame = NativeHealthSyncCodec.decodePlaintext(wire, false);
             var envelope = frame.envelope();
             var changes = envelope.changeSet();
             var status = envelope.status()) {
            assertEquals(state.identity(), envelope.requireIdentity());
            assertFalse(envelope.has(9));
            assertFalse(envelope.has(11));
            assertEquals(state.session(), NativeHealthSyncCodec.uuid(changes.bytes(2)));
            assertEquals(state.startDate(), changes.doubleValue(3), 0);
            assertEquals(Integer.valueOf(2), changes.int32(5));
            assertTrue(changes.children(1).isEmpty());
            assertNull(changes.bytes(4));
            assertEquals(Integer.valueOf(4), status.int32(1));
            assertTrue(status.children(2).isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthInitialChangesCodec.encode(state.phase(HealthChangesSessionStore.Phase.IDS_QUEUED)));
    }

    @Test
    public void invalidPreparedMetadataCannotCreateAFile() throws Exception {
        Path root = Files.createTempDirectory("changes-invalid");
        var store = new HealthChangesSessionStore(root);
        var profile = changesProfile();
        for (double date : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> store.prepare(profile, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), date, 60000));
        }
        assertNull(store.read(CHANGES_PAIR, CHANGES_LOCAL, CHANGES_PEER, profile.identity()));
    }

    @Test
    public void watchSyncIdentityDoesNotPreventReadOnlyStatusButMixedRestoreOrChangesDoes() {
        try (var child = NativeHealthSyncCodec.decodeEnvelope(new byte[]{66, 2, 8, 1, 90, 0});
             var restore = NativeHealthSyncCodec.decodeEnvelope(new byte[]{66, 2, 8, 1, 74, 0});
             var changes = NativeHealthSyncCodec.decodeEnvelope(new byte[]{66, 2, 8, 1, 58, 0});
             var absent = NativeHealthSyncCodec.decodeEnvelope(new byte[0])) {
            assertTrue(child.has(11));
            assertTrue(NativeHealthInitialChangesCodec.statusOnly(child));
            assertFalse(NativeHealthInitialChangesCodec.statusOnly(restore));
            assertFalse(NativeHealthInitialChangesCodec.statusOnly(changes));
            assertFalse(NativeHealthInitialChangesCodec.statusOnly(absent));
        }
    }

    // --- HealthExportReceiptTest ---

    private static final UUID EXPORT_PAIR = new UUID(0, 1);
    private static final UUID EXPORT_SAMPLE = new UUID(0, 2);

    @Test
    public void forkClientIdAndVersionAreCompatibleAcrossReplay() {
        assertEquals("apple-watch/00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000002",
                HealthExportReceipt.clientId(EXPORT_PAIR, EXPORT_SAMPLE));
        var pending = HealthExportReceipt.reserve(null, "first", 100);
        assertTrue(pending.version() > 1);
        assertFalse(pending.committed());
        assertSame(pending, HealthExportReceipt.reserve(pending, "first", 200));
        var committed = new HealthExportReceipt(pending.digest(), pending.version(), true);
        assertSame(committed, HealthExportReceipt.reserve(committed, "first", 300));
    }

    @Test
    public void correctedContentReservesNewVersionEvenWhenClockMovesBack() {
        var pending = HealthExportReceipt.reserve(null, "first", 1_700_000_000_000L);
        var correction = HealthExportReceipt.reserve(pending, "updated", 100);
        assertEquals(pending.version() + 1, correction.version());
        assertFalse(correction.committed());
    }

    @Test
    public void aPrunedLeadingStageCannotCreateOrOverwriteASleepSession() {
        UUID first = new UUID(0, 3);
        UUID later = new UUID(0, 4);
        UUID originalSession = new UUID(0, 5);
        UUID partialSession = new UUID(0, 6);
        var partial = new HealthSessionProjection.Sleep(partialSession, 20, 40, List.of(), List.of(later));
        assertNull(HealthSessionProjection.exportIdentity(partial, originalSession, Set.of(first, later)));
        var complete = new HealthSessionProjection.Sleep(partialSession, 10, 40, List.of(), List.of(first, later));
        assertEquals(originalSession, HealthSessionProjection.exportIdentity(complete, originalSession, Set.of(first, later)));
    }

    // --- HealthHistoryBackfillTest ---

    private static final UUID BACKFILL_PAIR = new UUID(0, 1);
    private static final UUID BACKFILL_LOCAL = new UUID(0, 2);
    private static final UUID BACKFILL_PEER = new UUID(0, 3);

    @Test
    public void rewindIsResumableAndLeavesLiveAnchorsIntact() throws Exception {
        Path root = directory.getRoot().toPath();
        var live = new HealthSyncAnchorStore(root.resolve("live"));
        live.write(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, Map.of(4L, 40L));
        var history = new HealthHistoryBackfill(root.resolve("history"));
        assertTrue(history.start(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, live.read(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER)));
        assertEquals(Map.of(4L, 0L), history.anchors(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertEquals(HealthHistoryBackfill.Progress.NONE, advanceBackfill(history, "0a06080210141828")); // gap
        assertEquals(HealthHistoryBackfill.Progress.NONE, advanceBackfill(history, "0a080802100018143001")); // speculative
        assertEquals(HealthHistoryBackfill.Progress.NONE, advanceBackfill(history, "0a080802100018143801")); // intermediate
        assertEquals(HealthHistoryBackfill.Progress.ADVANCED, advanceBackfill(history, "0a06080210001814"));

        history = new HealthHistoryBackfill(root.resolve("history"));
        assertTrue(history.start(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, Map.of(4L, 100L)));
        assertEquals(Map.of(4L, 20L), history.anchors(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertEquals(HealthHistoryBackfill.Progress.COMPLETE, advanceBackfill(history, "0a06080210141829"));
        assertFalse(history.active(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertEquals(Map.of(4L, 40L), live.read(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
    }

    @Test
    public void emptyOrForeignLiveScopeDoesNotStartReplay() throws Exception {
        var history = new HealthHistoryBackfill(directory.getRoot().toPath());
        assertFalse(history.start(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, Map.of()));
        assertTrue(history.start(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, Map.of(4L, 40L)));
        assertFalse(history.active(BACKFILL_PAIR, BACKFILL_LOCAL, new UUID(0, 4)));
        assertFalse(history.active(new UUID(0, 5), BACKFILL_LOCAL, BACKFILL_PEER));
    }

    @Test
    public void statusOnlyCompletionClearsActiveReplayWithoutAdvancingLiveAnchors() throws Exception {
        var history = new HealthHistoryBackfill(directory.getRoot().toPath());
        assertFalse(history.complete(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertTrue(history.start(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, Map.of(4L, 40L)));
        assertTrue(history.active(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertTrue(history.complete(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
        assertFalse(history.active(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER));
    }

    private static HealthHistoryBackfill.Progress advanceBackfill(HealthHistoryBackfill backfill, String wire) throws Exception {
        try (var page = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE_SET, BridgeTestBytes.hex(wire))) {
            return backfill.advance(BACKFILL_PAIR, BACKFILL_LOCAL, BACKFILL_PEER, page);
        }
    }

    // --- HealthInboundJournalTest ---

    private static final UUID INBOX_PAIR = UUID.fromString("11223344-5566-4777-8899-aabbccddeeff");
    private static final UUID INBOX_EPOCH = UUID.fromString("abcdefab-1234-4567-89ab-cdefabcdefab");

    private static byte[] mpPublicKey() {
        try (var identity = IdsMessageProtectionIdentity.generate(new SecureRandom())) {
            Map<String, byte[]> keys = IdsMessageProtectionIdentity.parsePublicBundle(identity.publicBundle());
            try {
                return keys.get("A").clone();
            } finally {
                IdsMessageProtectionIdentity.wipeValues(keys);
            }
        }
    }

    private static byte[] encrypted(int discriminator) {
        byte[] sed = new byte[16];
        sed[0] = (byte) discriminator;
        return AppleBinaryPropertyList.encode(Map.of("ekd", new byte[]{2, 0, 1, 0}, "sed", sed));
    }

    private static HealthDataEventCodec.Event inboxEvent(UUID epoch, UUID id, byte[] key, int value) {
        return new HealthDataEventCodec.Event(INBOX_PAIR, epoch, id, null, 2, 5, key, encrypted(value));
    }

    @Test
    public void privateFrameRetainsPairEpochResponseAndOriginalCiphertext() {
        byte[] key = mpPublicKey();
        byte[] payload = encrypted(1);
        UUID id = UUID.randomUUID();
        UUID reply = UUID.randomUUID();
        try (var event = new HealthDataEventCodec.Event(INBOX_PAIR, INBOX_EPOCH, id, reply, 3, 1, key, payload);
             var decoded = HealthDataEventCodec.decode(HealthDataEventCodec.encode(event))) {
            assertEquals(INBOX_PAIR, decoded.pair);
            assertEquals(INBOX_EPOCH, decoded.epoch);
            assertEquals(id, decoded.messageId);
            assertEquals(reply, decoded.responseTo);
            assertEquals(3, decoded.streamId);
            assertEquals(1, decoded.flags);
            assertArrayEquals(key, decoded.peerKey());
            assertArrayEquals(payload, decoded.encrypted());
            byte[] copy = decoded.encrypted();
            copy[0] = 0;
            assertArrayEquals(payload, decoded.encrypted());
        }
    }

    @Test
    public void plaintextWrongFieldsNonBlockCiphertextAndBoundsAreRejected() {
        byte[] key = mpPublicKey();
        for (byte[] bytes : new byte[][]{new byte[]{2, 0, 0},
                AppleBinaryPropertyList.encode(Map.of("sed", new byte[16])),
                AppleBinaryPropertyList.encode(Map.of("ekd", new byte[4], "sed", new byte[15])),
                AppleBinaryPropertyList.encode(Map.of("ekd", new byte[4097], "sed", new byte[16]))}) {
            assertThrows(IllegalArgumentException.class, () -> new HealthDataEventCodec.Event(
                    INBOX_PAIR, INBOX_EPOCH, UUID.randomUUID(), null, 2, 5, key, bytes));
        }
        assertThrows(IllegalArgumentException.class, () -> HealthDataEventCodec.decode(new byte[HealthDataEventCodec.MAX_FRAME + 1]));
        assertThrows(IllegalArgumentException.class, () -> new HealthDataEventCodec.Event(
                INBOX_PAIR, INBOX_EPOCH, UUID.randomUUID(), null, 0, 5, key, encrypted(0)));
    }

    @Test
    public void durableInboxSurvivesNewInstanceAndDeduplicatesAcrossEpochs() throws Exception {
        Path root = Files.createTempDirectory("health-inbox-test");
        byte[] key = mpPublicKey();
        UUID id = UUID.randomUUID();
        try (var first = inboxEvent(INBOX_EPOCH, id, key, 1);
             var duplicate = inboxEvent(UUID.randomUUID(), id, key, 1);
             var conflict = inboxEvent(INBOX_EPOCH, id, key, 2)) {
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, new HealthInboundJournal(root, INBOX_PAIR).stage(first, INBOX_EPOCH));
            assertEquals(HealthInboundJournal.Outcome.DUPLICATE, new HealthInboundJournal(root, INBOX_PAIR).stage(duplicate, duplicate.epoch));
            assertEquals(HealthInboundJournal.Outcome.CONFLICT, new HealthInboundJournal(root, INBOX_PAIR).stage(conflict, INBOX_EPOCH));
            try (var stored = HealthDataEventCodec.decode(Files.readAllBytes(root.resolve(INBOX_PAIR.toString()).resolve(id + ".aoverc")))) {
                assertArrayEquals(first.encrypted(), stored.encrypted());
            }
        }
    }

    @Test
    public void wrongPairEpochAndCorruptPriorRecordNeverOverwriteInbox() throws Exception {
        Path root = Files.createTempDirectory("health-inbox-test");
        UUID id = UUID.randomUUID();
        try (var incoming = inboxEvent(INBOX_EPOCH, id, mpPublicKey(), 1)) {
            assertThrows(IllegalArgumentException.class, () -> new HealthInboundJournal(root, UUID.randomUUID()).stage(incoming, INBOX_EPOCH));
            assertThrows(IllegalArgumentException.class, () -> new HealthInboundJournal(root, INBOX_PAIR).stage(incoming, UUID.randomUUID()));
            Path directory = root.resolve(INBOX_PAIR.toString());
            Files.createDirectories(directory);
            Path record = directory.resolve(id + ".aoverc");
            Files.write(record, new byte[]{1, 2, 3});
            assertEquals(HealthInboundJournal.Outcome.CONFLICT, new HealthInboundJournal(root, INBOX_PAIR).stage(incoming, INBOX_EPOCH));
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(record));
        }
    }

    @Test
    public void recordAndByteBudgetsKeepOldDataRatherThanSilentlyEvicting() throws Exception {
        byte[] key = mpPublicKey();
        Path countRoot = Files.createTempDirectory("health-inbox-limit");
        Path directory = countRoot.resolve(INBOX_PAIR.toString());
        Files.createDirectories(directory);
        for (int i = 0; i < HealthInboundJournal.MAX_RECORDS; i++) {
            Files.write(directory.resolve(i + ".tmp"), new byte[0]);
        }
        try (var incoming = inboxEvent(INBOX_EPOCH, UUID.randomUUID(), key, 1)) {
            assertEquals(HealthInboundJournal.Outcome.FULL, new HealthInboundJournal(countRoot, INBOX_PAIR).stage(incoming, INBOX_EPOCH));
            Path sizeRoot = Files.createTempDirectory("health-inbox-size");
            directory = sizeRoot.resolve(INBOX_PAIR.toString());
            Files.createDirectories(directory);
            try (var file = new RandomAccessFile(directory.resolve("abandoned.tmp").toFile(), "rw")) {
                file.setLength(HealthInboundJournal.MAX_TOTAL_BYTES);
            }
            assertEquals(HealthInboundJournal.Outcome.FULL, new HealthInboundJournal(sizeRoot, INBOX_PAIR).stage(incoming, INBOX_EPOCH));
        }
    }

    @Test
    public void ciphertextBeforeKeysSurvivesRestartAndReplaysItsOriginalEpoch() throws Exception {
        Path root = Files.createTempDirectory("health-before-keys");
        UUID id = UUID.randomUUID();
        byte[] encrypted = encrypted(7);
        UUID reply = UUID.randomUUID();
        try (var first = new HealthDataEventCodec.Event(INBOX_PAIR, INBOX_EPOCH, id, reply, 2, 5, null, encrypted)) {
            assertEquals(HealthInboundJournal.Outcome.STAGED_ENCRYPTED, new HealthInboundJournal(root, INBOX_PAIR).stage(first, INBOX_EPOCH));
        }
        byte[] before = Files.readAllBytes(root.resolve(INBOX_PAIR.toString()).resolve(id + ".aoverc"));
        int[] reads = {0};
        assertEquals(1, new HealthInboundJournal(root, INBOX_PAIR).replay(event -> {
            assertNull(event.peerKey());
            assertEquals(INBOX_EPOCH, event.epoch);
            assertEquals(reply, event.responseTo);
            assertEquals(id, event.messageId);
            assertArrayEquals(encrypted, event.encrypted());
            reads[0]++;
        }));
        assertEquals(1, reads[0]);
        try (var redelivered = new HealthDataEventCodec.Event(INBOX_PAIR, UUID.randomUUID(), id, reply, 3, 5, mpPublicKey(), encrypted)) {
            assertEquals(HealthInboundJournal.Outcome.DUPLICATE, new HealthInboundJournal(root, INBOX_PAIR).stage(redelivered, redelivered.epoch));
        }
        assertArrayEquals(before, Files.readAllBytes(root.resolve(INBOX_PAIR.toString()).resolve(id + ".aoverc")));
    }

    @Test
    public void replayRejectsChangedPairFilenameCorruptionAndOverBudgetWithoutDeleting() throws Exception {
        Path root = Files.createTempDirectory("health-replay-invalid");
        UUID id = UUID.randomUUID();
        Path directory = root.resolve(INBOX_PAIR.toString());
        Files.createDirectories(directory);
        byte[] bytes;
        try (var event = inboxEvent(INBOX_EPOCH, id, null, 1)) {
            bytes = HealthDataEventCodec.encode(event);
        }
        Path wrong = directory.resolve(UUID.randomUUID() + ".aoverc");
        Files.write(wrong, bytes);
        assertThrows(IOException.class, () -> new HealthInboundJournal(root, INBOX_PAIR).replay(e -> fail("Invalid identity delivered")));
        assertArrayEquals(bytes, Files.readAllBytes(wrong));
        Files.delete(wrong);
        Path corrupt = directory.resolve(id + ".aoverc");
        Files.write(corrupt, new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> new HealthInboundJournal(root, INBOX_PAIR).replay(e -> fail("Corruption delivered")));
        assertTrue(Files.exists(corrupt));
        Files.delete(corrupt);
        for (int i = 0; i <= HealthInboundJournal.MAX_RECORDS; i++) {
            Files.write(directory.resolve(i + ".tmp"), new byte[0]);
        }
        assertThrows(IOException.class, () -> new HealthInboundJournal(root, INBOX_PAIR).replay(e -> fail("Over-budget delivered")));
    }

    @Test
    public void versionOneInboxIsStillReadableButMissingKeyIsNotValidVersionOne() {
        byte[] key = mpPublicKey();
        UUID id = UUID.randomUUID();
        Map<String, Object> legacy = new LinkedHashMap<>(Map.of("v", 1L, "pair", INBOX_PAIR.toString(),
                "epoch", INBOX_EPOCH.toString(), "id", id.toString(), "stream", 2L, "flags", 5L,
                "peerA", key, "encrypted", encrypted(1)));
        try (var decoded = HealthDataEventCodec.decode(AppleBinaryPropertyList.encode(legacy))) {
            assertArrayEquals(key, decoded.peerKey());
        }
        legacy.remove("peerA");
        assertThrows(IllegalArgumentException.class, () -> HealthDataEventCodec.decode(AppleBinaryPropertyList.encode(legacy)));
        legacy.put("v", 2L);
        legacy.put("peerA", "unverified-placeholder");
        assertThrows(IllegalArgumentException.class, () -> HealthDataEventCodec.decode(AppleBinaryPropertyList.encode(legacy)));
    }

    // --- HealthObservationQueueTest ---

    @Test
    public void callerBufferIsClonedAndWorkBufferWipedAfterCompletion() throws Exception {
        var queue = new HealthObservationQueue(2);
        var started = new CountDownLatch(1);
        var read = new CountDownLatch(1);
        byte[] input = {1, 2, 3};
        var captured = new AtomicReference<byte[]>();
        var seen = new AtomicReference<byte[]>();
        assertTrue(queue.submit(input, owned -> {
            captured.set(owned);
            started.countDown();
            try {
                read.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            seen.set(owned.clone());
        }));
        assertTrue(started.await(2, TimeUnit.SECONDS));
        input[0] = 99;
        read.countDown();
        queue.close();
        assertTrue(queue.awaitTermination(2, TimeUnit.SECONDS));
        assertArrayEquals(new byte[]{1, 2, 3}, seen.get());
        assertArrayEquals(new byte[3], captured.get());
    }

    @Test
    public void fullQueueRefusesWorkAndCloseDiscardsPendingConsumers() throws Exception {
        var queue = new HealthObservationQueue(1);
        var started = new CountDownLatch(1);
        var pendingRan = new AtomicBoolean();
        assertTrue(queue.submit(new byte[]{1}, owned -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }));
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertTrue(queue.submit(new byte[]{2}, owned -> pendingRan.set(true)));
        byte[] rejected = {3};
        assertFalse(queue.submit(rejected, owned -> fail("Rejected work ran")));
        assertArrayEquals(new byte[]{3}, rejected);
        queue.close();
        assertTrue(queue.awaitTermination(2, TimeUnit.SECONDS));
        assertFalse(pendingRan.get());
        assertFalse(queue.submit(new byte[]{4}, owned -> fail("Closed work ran")));
    }

    @Test
    public void invalidWorkDoesNotEnterQueue() throws Exception {
        try (var queue = new HealthObservationQueue(1)) {
            assertThrows(IllegalArgumentException.class, () -> queue.submit(null, b -> {}));
            assertThrows(IllegalArgumentException.class, () -> queue.submit(new byte[NativeHealthSyncCodec.MAX_BYTES + 1], b -> {}));
            assertThrows(IllegalArgumentException.class, () -> queue.submit(new byte[0], null));
        }
    }

    // --- HealthPeerIdentityStoreTest ---

    private static final UUID PEER_STORE_PAIR = UUID.fromString("11223344-5566-4777-8899-aabbccddeeff");
    private static final UUID PEER_STORE_LOCAL = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID PEER_STORE_PEER = UUID.fromString("11111111-2222-4333-8444-555555555555");

    @Test
    public void restartRetainsKeyOnlyForTheSamePairAndBothIdsIdentities() throws Exception {
        Path dir = Files.createTempDirectory("health-peer-key");
        byte[] key = mpPublicKey();
        UUID epoch = UUID.randomUUID();
        var store = new HealthPeerIdentityStore(dir);
        assertNull(store.read(PEER_STORE_PAIR, PEER_STORE_LOCAL, PEER_STORE_PEER));
        try (var identity = new HealthPeerIdentityCodec.Identity(PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER, key)) {
            store.store(identity, PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER);
        }
        assertArrayEquals(key, new HealthPeerIdentityStore(dir).read(PEER_STORE_PAIR, PEER_STORE_LOCAL, PEER_STORE_PEER));
        assertNull(store.read(UUID.randomUUID(), PEER_STORE_LOCAL, PEER_STORE_PEER));
        assertThrows(IOException.class, () -> store.read(PEER_STORE_PAIR, UUID.randomUUID(), PEER_STORE_PEER));
        assertThrows(IOException.class, () -> store.read(PEER_STORE_PAIR, PEER_STORE_LOCAL, UUID.randomUUID()));
    }

    @Test
    public void staleEpochWrongInstallationAndWrongPairNeverReplaceSavedKey() throws Exception {
        Path dir = Files.createTempDirectory("health-peer-key");
        UUID epoch = UUID.randomUUID();
        var store = new HealthPeerIdentityStore(dir);
        byte[] key = mpPublicKey();
        try (var identity = new HealthPeerIdentityCodec.Identity(PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER, key)) {
            store.store(identity, PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER);
            byte[] before = Files.readAllBytes(dir.resolve(PEER_STORE_PAIR + ".public"));
            assertThrows(IllegalArgumentException.class, () -> store.store(identity, PEER_STORE_PAIR, UUID.randomUUID(), PEER_STORE_LOCAL, PEER_STORE_PEER));
            assertThrows(IllegalArgumentException.class, () -> store.store(identity, UUID.randomUUID(), epoch, PEER_STORE_LOCAL, PEER_STORE_PEER));
            assertThrows(IllegalArgumentException.class, () -> store.store(identity, PEER_STORE_PAIR, epoch, UUID.randomUUID(), PEER_STORE_PEER));
            assertArrayEquals(before, Files.readAllBytes(dir.resolve(PEER_STORE_PAIR + ".public")));
        }
    }

    @Test
    public void malformedOversizedAndCorruptKeysAreRejected() throws Exception {
        byte[] key = mpPublicKey();
        UUID epoch = UUID.randomUUID();
        try (var identity = new HealthPeerIdentityCodec.Identity(PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER, key);
             var decoded = HealthPeerIdentityCodec.decode(HealthPeerIdentityCodec.encode(identity))) {
            byte[] copy = decoded.key();
            copy[0] = 0;
            assertArrayEquals(key, decoded.key());
        }
        assertThrows(IllegalArgumentException.class, () -> new HealthPeerIdentityCodec.Identity(PEER_STORE_PAIR, epoch, PEER_STORE_LOCAL, PEER_STORE_PEER, new byte[10]));
        assertThrows(IllegalArgumentException.class, () -> HealthPeerIdentityCodec.decode(new byte[8193]));
        assertThrows(IllegalArgumentException.class, () -> HealthPeerIdentityCodec.decode(AppleBinaryPropertyList.encode(
                Map.of("v", 1L, "pair", PEER_STORE_PAIR.toString(), "epoch", epoch.toString(), "local", PEER_STORE_LOCAL.toString(), "peer", PEER_STORE_PEER.toString(), "A", key, "extra", true))));
        Path dir = Files.createTempDirectory("health-peer-corrupt");
        Files.write(dir.resolve(PEER_STORE_PAIR + ".public"), new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> new HealthPeerIdentityStore(dir).read(PEER_STORE_PAIR, PEER_STORE_LOCAL, PEER_STORE_PEER));
    }

    // --- HealthSyncStateStoreTest ---

    private static final UUID STATE_PAIR = UUID.fromString("11223344-5566-4777-8899-aabbccddeeff");
    private static final UUID STATE_LOCAL = UUID.randomUUID();
    private static final UUID STATE_PEER = UUID.randomUUID();
    private static final UUID STATE_NATIVE = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final UUID STATE_HEALTH = UUID.randomUUID();

    private static HealthSyncStateStore stateStore() throws Exception {
        var store = new HealthSyncStateStore(Files.createTempDirectory("health-state"));
        store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", () -> STATE_HEALTH);
        return store;
    }

    private static HealthSyncStateStore.State preparedState(HealthSyncStateStore store) throws Exception {
        return store.prepare(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), 60000, UUID.randomUUID(), UUID.randomUUID());
    }

    private static NativeHealthRestoreCodec.Header restoreHeader(HealthSyncStateStore.State state, int code, long seq) {
        var status = switch (code) {
            case 1 -> NativeHealthRestoreCodec.Status.START;
            case 2 -> NativeHealthRestoreCodec.Status.FINISHED;
            case 3 -> NativeHealthRestoreCodec.Status.ABORT;
            default -> NativeHealthRestoreCodec.Status.UNKNOWN;
        };
        return new NativeHealthRestoreCodec.Header(state.session(), seq, code, status, List.of());
    }

    private static HealthSyncStateStore.State stateResponse(HealthSyncStateStore store, HealthSyncStateStore.State state, int code, long sequence) throws Exception {
        return store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 100, state.identity(), restoreHeader(state, code, sequence));
    }

    @Test
    public void durableIdentityReloadNeverRegeneratesOrSubstitutesOwnerPair() throws Exception {
        Path root = Files.createTempDirectory("health-state-reload");
        var store = new HealthSyncStateStore(root);
        var first = store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", () -> STATE_HEALTH);
        assertEquals(STATE_NATIVE, first.persistent());
        assertNotEquals(STATE_PAIR, first.persistent());
        assertEquals(STATE_HEALTH, first.health());
        assertEquals("com.apple.health.AAAAAAAA-BBBB-4CCC-8DDD-EEEEEEEEEEEE", first.source());
        assertEquals(first, new HealthSyncStateStore(root).initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", () -> {
            fail("Identity regenerated");
            return null;
        }));
        assertThrows(IOException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), "Watch7,5", "23S303", () -> {
            fail("Registry mismatch regenerated");
            return null;
        }));
        assertEquals(first, store.read(STATE_PAIR, STATE_LOCAL, STATE_PEER));
        assertEquals(STATE_NATIVE, first.registry());
        assertThrows(IOException.class, () -> store.read(STATE_PAIR, UUID.randomUUID(), STATE_PEER));
        assertThrows(IOException.class, () -> store.read(STATE_PAIR, STATE_LOCAL, UUID.randomUUID()));
    }

    @Test
    public void invalidContextAndUnknownTargetDoNotInvokeUuidSupplier() throws Exception {
        var store = new HealthSyncStateStore(Files.createTempDirectory("health-unsupported"));
        Supplier<UUID> unused = () -> {
            fail("Generated before validating context");
            return null;
        };
        assertThrows(IllegalArgumentException.class, () -> store.initialize(null, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_LOCAL, STATE_NATIVE, "Watch7,5", "23S303", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch3,4", "23S303", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "24R365", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "20R361", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303 ", unused));
        assertNull(store.read(STATE_PAIR, STATE_LOCAL, STATE_PEER));
        // Watch6,9 / 23S620 and Watch7,13 / 23S620 are verified watchOS 26 Health profiles.
        var w69 = store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch6,9", "23S620", () -> STATE_HEALTH);
        assertEquals(STATE_NATIVE, w69.persistent());
        var w713Store = new HealthSyncStateStore(Files.createTempDirectory("health-w713"));
        // Cross-generation hardware/OS combinations remain strictly rejected.
        assertThrows(IllegalArgumentException.class, () -> w713Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,13", "22R349", unused));
        assertThrows(IllegalArgumentException.class, () -> w713Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,17", "22R349", unused));
        assertThrows(IllegalArgumentException.class, () -> w713Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,17", "16U569", unused));
        assertThrows(IllegalArgumentException.class, () -> w713Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,1", "22R349", unused));
        var w713 = w713Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,13", "23S620", () -> STATE_HEALTH);
        assertEquals(STATE_NATIVE, w713.persistent());
        assertNotNull(NativeHealthTypeCatalog.lookup("23S620", 5L));
    }

    @Test
    public void watchOs1011UsesProtocolVersion15AndKeepsItsExistingIdentity() throws Exception {
        var store = new HealthSyncStateStore(Files.createTempDirectory("health-watchos10"));
        Supplier<UUID> unused = () -> {
            fail("Generated before validating profile");
            return null;
        };
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch3,4", "21S71", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,10", "20R361", unused));
        assertThrows(IllegalArgumentException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,10", "21S1", unused));
        var state = store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,10", "21S71", () -> STATE_HEALTH);
        assertEquals(15, state.identity().version());
        assertEquals(state, store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,10", "21S71", unused));
        assertThrows(IOException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", unused));
    }

    @Test
    public void universalWatchOs10And11And26ProfilesUseVerifiedProtocolVersions() throws Exception {
        var se40Store = new HealthSyncStateStore(Files.createTempDirectory("health-w59-1011"));
        assertEquals(15, se40Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch5,9", "21S71", () -> STATE_HEALTH).version());
        var s6Store = new HealthSyncStateStore(Files.createTempDirectory("health-w61-1031"));
        assertEquals(15, s6Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch6,1", "21S651", () -> STATE_HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("21S651", 292L));
        assertNull(NativeHealthTypeCatalog.lookup("21S651", 294L));
        var s10Store = new HealthSyncStateStore(Files.createTempDirectory("health-w78-11"));
        assertEquals(16, s10Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,8", "22R349", () -> STATE_HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("22R349", 314L));
        assertNull(NativeHealthTypeCatalog.lookup("22R349", 341L));
        var w26Store = new HealthSyncStateStore(Files.createTempDirectory("health-w61-26"));
        assertEquals(17, w26Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch6,1", "23U95", () -> STATE_HEALTH).version());
        assertNotNull(NativeHealthTypeCatalog.lookup("23U95", 341L));

        // SE 3 (Watch7,13-7,16) and Series 11 (Watch7,17-7,20) across watchOS 26 trains
        for (String product : new String[]{"Watch7,14", "Watch7,15", "Watch7,16", "Watch7,17", "Watch7,18", "Watch7,19", "Watch7,20"}) {
            for (String build : new String[]{"23R350", "23S303", "23S620", "23U67", "23U95", "23V100"}) {
                assertTrue(product + " on " + build, HealthSyncStateStore.isSupportedProfile(product, build));
                assertEquals(17, HealthSyncStateStore.protocolVersionForBuild(build));
            }
        }
        var s11Store = new HealthSyncStateStore(Files.createTempDirectory("health-w717-26"));
        assertEquals(17, s11Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,17", "23U67", () -> STATE_HEALTH).version());
        var se3Store = new HealthSyncStateStore(Files.createTempDirectory("health-w715-26"));
        assertEquals(17, se3Store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,15", "23R350", () -> STATE_HEALTH).version());

        // Unverified watchOS trains and malformed builds always return -1 and false
        for (String badBuild : new String[]{"17S84", "18R382", "19R346", "20R361", "24R365", null, "", "23S303 ", " 23S303", "23S", "23S1", "99Z999"}) {
            assertEquals(-1, HealthSyncStateStore.protocolVersionForBuild(badBuild));
            assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,5", badBuild));
        }
        // Impossible cross-generation hardware/OS combinations
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch3,4", "23S620"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "16U569"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch7,17", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile("Watch5,1", "22R349"));
        assertFalse(HealthSyncStateStore.isSupportedProfile(null, "23S620"));
    }

    @Test
    public void corruptOversizedSymlinkAndTruncatedFilesNeverRegenerate() throws Exception {
        for (int kind = 0; kind < 4; kind++) {
            Path root = Files.createTempDirectory("health-corrupt");
            Path file = root.resolve(STATE_PAIR + ".state");
            var store = new HealthSyncStateStore(root);
            store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", () -> STATE_HEALTH);
            byte[] valid = Files.readAllBytes(file);
            if (kind == 0) {
                valid[15] ^= 1;
                Files.write(file, valid);
            }
            if (kind == 1) {
                Files.write(file, new byte[1025]);
            }
            if (kind == 2) {
                Path target = root.resolve("original");
                Files.move(file, target);
                Files.createSymbolicLink(file, target);
            }
            if (kind == 3) {
                Files.write(file, new byte[31]);
            }
            assertThrows(IOException.class, () -> store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch7,5", "23S303", () -> {
                fail("Corruption regenerated");
                return null;
            }));
        }
    }

    @Test
    public void preparedSessionSurvivesRestartAndCannotBeReissuedWithinEpoch() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(state, store.read(STATE_PAIR, STATE_LOCAL, STATE_PEER));
        assertEquals(1, state.sequence());
        assertEquals(1, state.revision());
        assertThrows(IllegalStateException.class, () -> store.prepare(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), 60001, UUID.randomUUID(), UUID.randomUUID()));
        assertEquals(state, store.read(STATE_PAIR, STATE_LOCAL, STATE_PEER));
    }

    @Test
    public void ackNeverFinishesAndDuplicateQueueCannotRollBackNativeStart() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(state, store.receipt(STATE_PAIR, STATE_LOCAL, STATE_PEER, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.APP_ACK_RECEIVED)));
        var queued = store.receipt(STATE_PAIR, STATE_LOCAL, STATE_PEER, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.IDS_QUEUED));
        assertEquals(HealthSyncStateStore.Phase.IDS_QUEUED, queued.phase());
        assertEquals(queued, store.receipt(STATE_PAIR, STATE_LOCAL, STATE_PEER, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.IDS_QUEUED)));
        var started = stateResponse(store, state, 1, 123456789012L);
        assertEquals(1, started.sequence());
        assertEquals(started, store.receipt(STATE_PAIR, STATE_LOCAL, STATE_PEER, new BridgeCommandCodec.Status(state.message(), state.epoch(), BridgeCommandCodec.Stage.IDS_QUEUED)));
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED, stateResponse(store, state, 2, 1).phase());
        assertThrows(IllegalStateException.class, () -> store.prepare(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), 60001, UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    public void everyNativeResponseOwnerMustMatchBeforeAnyTransition() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        var good = restoreHeader(state, 2, 1);
        assertEquals(state, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), state.message(), 100, state.identity(), good));
        assertEquals(state, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), UUID.randomUUID(), 100, state.identity(), good));
        for (var identity : List.of(new NativeHealthSyncCodec.Identity(16, STATE_NATIVE, STATE_HEALTH),
                new NativeHealthSyncCodec.Identity(17, UUID.randomUUID(), STATE_HEALTH), new NativeHealthSyncCodec.Identity(17, STATE_NATIVE, UUID.randomUUID()))) {
            assertEquals(state, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 100, identity, good));
        }
        var foreign = new NativeHealthRestoreCodec.Header(UUID.randomUUID(), 1, 2, NativeHealthRestoreCodec.Status.FINISHED, List.of());
        assertEquals(state, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 100, state.identity(), foreign));
    }

    @Test
    public void unknownDeletionAndOutOfSequenceResultsDoNotFinish() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(state, stateResponse(store, state, 55, 1));
        var deleting = new NativeHealthRestoreCodec.Header(state.session(), 1, 2, NativeHealthRestoreCodec.Status.FINISHED, List.of(STATE_HEALTH));
        assertEquals(state, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 100, state.identity(), deleting));
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, stateResponse(store, state, 2, 2).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, stateResponse(store, state, 2, 1).phase());
    }

    @Test
    public void expiredAndDisconnectedSessionsNeverReviveAndReconnectRetainsHealthIds() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(HealthSyncStateStore.Phase.EXPIRED, store.response(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 60000, state.identity(), restoreHeader(state, 2, 1)).phase());
        assertEquals(HealthSyncStateStore.Phase.EXPIRED, stateResponse(store, state, 2, 1).phase());
        var renewed = preparedState(store);
        assertNotEquals(state.message(), renewed.message());
        assertEquals(state.identity(), renewed.identity());
        assertEquals(renewed, store.disconnected(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch()));
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, store.disconnected(STATE_PAIR, STATE_LOCAL, STATE_PEER, renewed.epoch()).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, stateResponse(store, renewed, 2, 1).phase());
    }

    @Test
    public void abortAndSendFailureAreDurableTerminalStates() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(HealthSyncStateStore.Phase.REMOTE_ABORT, stateResponse(store, state, 3, 1).phase());
        assertEquals(HealthSyncStateStore.Phase.REMOTE_ABORT, store.read(STATE_PAIR, STATE_LOCAL, STATE_PEER).phase());
        var retry = preparedState(store);
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, store.receipt(STATE_PAIR, STATE_LOCAL, STATE_PEER, new BridgeCommandCodec.Status(retry.message(), retry.epoch(), BridgeCommandCodec.Stage.FAILED)).phase());
        assertEquals(HealthSyncStateStore.Phase.UNKNOWN, stateResponse(store, retry, 2, 1).phase());
    }

    @Test
    public void deadlineTaskExpiresOnlyItsPendingSessionWithoutChangingFinishedOrNewerSession() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        assertEquals(state, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 59999));
        assertEquals(state, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), state.message(), 60000));
        assertEquals(state, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), UUID.randomUUID(), 60000));
        assertEquals(HealthSyncStateStore.Phase.EXPIRED, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 60000).phase());
        var current = preparedState(store);
        assertEquals(current, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, state.epoch(), state.message(), 100000));
        var finished = stateResponse(store, current, 2, 1);
        assertEquals(finished, store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, current.epoch(), current.message(), 100000));
    }

    @Test
    public void nativeEmptyOutgoingRestoreHasExactHeaderIdentitiesAndNoDeletionOrSyncIdentity() throws Exception {
        var store = stateStore();
        var state = preparedState(store);
        byte[] wire = NativeHealthInitialRestoreCodec.encode(state);
        assertEquals(1, wire[0]);
        assertEquals(0, wire[1]);
        assertEquals(0, wire[2]);
        try (var frame = NativeHealthSyncCodec.decodePlaintext(wire, false);
             var envelope = frame.envelope();
             var restore = envelope.restore()) {
            assertEquals(state.identity(), envelope.requireIdentity());
            assertFalse(envelope.has(7));
            assertFalse(envelope.has(8));
            assertFalse(envelope.has(11));
            var header = NativeHealthRestoreCodec.requireHeader(restore);
            assertEquals(state.session(), header.identifier());
            assertEquals(1, header.sequence());
            assertEquals(2, header.statusCode());
            assertTrue(header.obliterated().isEmpty());
            assertEquals(state.source(), new String(restore.bytes(4), StandardCharsets.UTF_8));
        }
        assertThrows(IllegalArgumentException.class, () -> NativeHealthInitialRestoreCodec.encode(state.phase(HealthSyncStateStore.Phase.IDS_QUEUED)));
    }

    @Test
    public void manualRetryInSameEpochRecoversFromExpiredAndRefusesPendingOrFinished() throws Exception {
        var store = stateStore();
        var first = preparedState(store);
        assertThrows(IllegalStateException.class, () -> store.prepareRetry(STATE_PAIR, STATE_LOCAL, STATE_PEER, first.epoch(), 120000, UUID.randomUUID(), UUID.randomUUID()));
        var expired = store.expire(STATE_PAIR, STATE_LOCAL, STATE_PEER, first.epoch(), first.message(), 60000);
        assertEquals(HealthSyncStateStore.Phase.EXPIRED, expired.phase());
        var retried = store.prepareRetry(STATE_PAIR, STATE_LOCAL, STATE_PEER, first.epoch(), 180000, UUID.randomUUID(), UUID.randomUUID());
        assertEquals(first.epoch(), retried.epoch());
        assertEquals(first.identity(), retried.identity());
        assertNotEquals(first.message(), retried.message());
        assertEquals(HealthSyncStateStore.Phase.PREPARED, retried.phase());
        var finished = stateResponse(store, retried, 2, 1);
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED, finished.phase());
        assertThrows(IllegalStateException.class, () -> store.prepareRetry(STATE_PAIR, STATE_LOCAL, STATE_PEER, first.epoch(), 240000, UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test
    public void watchOs53Series3UsesProtocolVersion10AndLegacyObjectTypeAnchors() throws Exception {
        Path root = Files.createTempDirectory("health-state-s3-16u569");
        var store = new HealthSyncStateStore(root);
        var state = store.initialize(STATE_PAIR, STATE_LOCAL, STATE_PEER, STATE_NATIVE, "Watch3,4", "16U569", () -> STATE_HEALTH);
        assertEquals(10, state.version());
        assertEquals(state, new HealthSyncStateStore(root).read(STATE_PAIR, STATE_LOCAL, STATE_PEER));
        assertNotNull(NativeHealthTypeCatalog.lookup("16U569", 5L));

        var prepared = store.prepare(STATE_PAIR, STATE_LOCAL, STATE_PEER, UUID.randomUUID(), 60000, UUID.randomUUID(), UUID.randomUUID());
        byte[] restoreWire = NativeHealthInitialRestoreCodec.encode(prepared);
        try (var frame = NativeHealthSyncCodec.decodePlaintext(restoreWire, false);
             var env = frame.envelope()) {
            assertEquals(10, env.requireIdentity().version());
            assertEquals(prepared.identity(), env.requireIdentity());
        }

        var finished = stateResponse(store, prepared, 2, 1);
        assertEquals(HealthSyncStateStore.Phase.REMOTE_FINISHED, finished.phase());
        var changesState = new HealthChangesSessionStore.State(
                STATE_PAIR, STATE_LOCAL, STATE_PEER, finished.identity(), UUID.randomUUID(), UUID.randomUUID(),
                finished.epoch(), 1000.0, 120000L, HealthChangesSessionStore.Phase.PREPARED, null, 0);
        var anchors = new LinkedHashMap<Long, Long>();
        anchors.put(1L, 7L);
        anchors.put(4L, 42L);
        anchors.put(19L, 3L);
        byte[] changesWire = NativeHealthInitialChangesCodec.encodeWithAnchors(
                changesState, anchors, NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED);
        try (var frame = NativeHealthSyncCodec.decodePlaintext(changesWire, false);
             var env = frame.envelope();
             var status = env.status()) {
            assertEquals(10, env.requireIdentity().version());
            assertEquals(Integer.valueOf(NativeHealthInitialChangesCodec.STATUS_CHANGES_REQUESTED), status.int32(1));
            var encodedAnchors = status.children(2);
            assertEquals(3, encodedAnchors.size());
            assertEquals(Integer.valueOf(4), encodedAnchors.get(0).int32(1));
            assertEquals(Long.valueOf(7L), encodedAnchors.get(0).int64(2));
            assertEquals(Long.valueOf(1L), encodedAnchors.get(0).children(3).get(0).int64(2));
            assertEquals(Integer.valueOf(2), encodedAnchors.get(1).int32(1));
            assertEquals(Long.valueOf(42L), encodedAnchors.get(1).int64(2));
            assertEquals(Long.valueOf(4L), encodedAnchors.get(1).children(3).get(0).int64(2));
            assertEquals(Integer.valueOf(19), encodedAnchors.get(2).int32(1));
            assertEquals(Long.valueOf(3L), encodedAnchors.get(2).int64(2));
            assertEquals(Long.valueOf(19L), encodedAnchors.get(2).children(3).get(0).int64(2));
        }

        for (int[] pair : new int[][]{{4, 1}, {18, 18}, {19, 19}}) {
            byte[] legacyChange = new byte[]{0x08, (byte) pair[0]};
            try (var node = NativeHealthChangesCodec.decode(NativeHealthChangesCodec.Schema.CHANGE, legacyChange)) {
                assertEquals(NativeHealthChangesCodec.Schema.OBJECT_COLLECTION, NativeHealthObjectCodec.schemaFor(node));
                assertEquals(Long.valueOf(pair[1]), HealthSyncAnchorStore.entityCode(node));
            }
        }
    }
}
