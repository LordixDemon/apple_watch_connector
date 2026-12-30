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

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.KeyGenerator;
import org.junit.Test;

public final class NotificationQueueAndPolicyTest {

    private static byte[] fingerprint(int value) {
        return BridgeTestBytes.repeated(value, 32);
    }

    private static void post(NotificationMirrorQueue q, int revision) {
        post(q, "chat-a", revision);
    }

    private static void post(NotificationMirrorQueue q, String key, int revision) {
        q.upsert(key, "com.chat", fingerprint(revision), i -> new byte[]{8, (byte) revision});
    }

    private static NotificationMirrorQueue restart(NotificationMirrorQueue q) {
        byte[] snapshot = q.encode();
        try {
            return NotificationMirrorQueue.decode(snapshot);
        } finally {
            BridgeTestBytes.wipe(snapshot);
        }
    }

    // --- NotificationActionClaimTest ---

    @Test
    public void oldCardCannotExecuteActionAgainstUpdatedAndroidPendingIntent() {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var old = q.entries().get(0).identity();
        String oldAction = NotificationMirrorQueue.replyIdentifier(old);
        post(q, 2);
        var current = q.entries().get(0).identity();
        assertEquals(old.publisherId(), current.publisherId());
        assertNotEquals(oldAction, NotificationMirrorQueue.replyIdentifier(current));
        assertFalse(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), oldAction));
        assertFalse(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), current.publisherId() + ".reply"));
        assertTrue(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), NotificationMirrorQueue.replyIdentifier(current)));
    }

    @Test
    public void replyClaimSurvivesTransportReceiptProcessRestartAndUncertainAndroidOutcome() {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var entry = q.entries().get(0);
        var i = entry.identity();
        String action = NotificationMirrorQueue.replyIdentifier(i);
        assertTrue(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.acknowledge(entry.revision()));
        q = restart(q);
        // Even if Android effect/receipt is unknown, restart cannot invoke the same PendingIntent twice.
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.entries().get(0).replyClaimed());
        assertFalse(q.entries().get(0).pending());
        post(q, 2);
        var next = q.entries().get(0).identity();
        assertTrue(q.claimReply(next.publisherId(), next.recordId(), next.sectionId(), NotificationMirrorQueue.replyIdentifier(next)));
    }

    @Test
    public void invalidRecipientDoesNotConsumeValidActionAndDismissReplayStaysClaimedAcrossUpdates() {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var i = q.entries().get(0).identity();
        String action = NotificationMirrorQueue.replyIdentifier(i);
        assertFalse(q.claimReply(i.publisherId(), "other-record", i.sectionId(), action));
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), "other.app", action));
        assertFalse(q.claimDismiss("unknown", null, i.sectionId()));
        assertTrue(q.claimDismiss(i.publisherId(), i.recordId(), i.sectionId()));
        q = restart(q);
        post(q, 2);
        assertFalse(q.claimDismiss(i.publisherId(), i.recordId(), i.sectionId()));
        assertTrue(q.remove("chat-a"));
        post(q, 3);
        var replacement = q.entries().get(1).identity();
        assertNotEquals(i.publisherId(), replacement.publisherId());
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.claimDismiss(replacement.publisherId(), replacement.recordId(), replacement.sectionId()));
    }

    @Test
    public void fixedVersionOneFixtureMigratesWithoutLosingPendingWorkOrIds() {
        // Frozen pre-345 journal format; not emitted by the current serializer.
        byte[] v1 = BridgeTestBytes.hex("41574e5101000000010001610008636f6d2e63686174000350554200035245430005544f4b454e"
                + "00000000000000000000000000000001"
                + "0000000000000000000000000000000000000000000000000000000000000000"
                + "0001000000020801");
        var q = NotificationMirrorQueue.decode(v1);
        var e = q.entries().get(0);
        assertEquals("a", e.identity().androidKey());
        assertEquals("PUB", e.identity().publisherId());
        assertEquals(new UUID(0, 1), e.revision());
        assertTrue(e.pending());
        assertFalse(e.replyClaimed());
        assertFalse(e.dismissClaimed());
        assertArrayEquals(new byte[]{8, 1}, e.payload());
        byte[] migrated = q.encode();
        assertEquals(3, migrated[4]);
        assertEquals(e.identity(), NotificationMirrorQueue.decode(migrated).entries().get(0).identity());
        assertFalse(NotificationMirrorQueue.decode(migrated).hasDelivered("a"));
        migrated[4] = 4;
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(migrated));
    }

    @Test
    public void fixedVersionTwoFixtureMigratesLosslesslyToVersionThree() throws Exception {
        // Construct a frozen v2 journal with two entries: one pending (not delivered), one acked (delivered).
        var buffer = new ByteArrayOutputStream();
        var out = new DataOutputStream(buffer);
        out.writeInt(0x41574e51);
        out.writeByte(2); // v2
        out.writeInt(2);
        // Entry 1: pending=true, removal=false, replyClaimed=false, dismissClaimed=false
        out.writeUTF("k-pending");
        out.writeUTF("com.chat");
        out.writeUTF("PUB-1");
        out.writeUTF("REC-1");
        out.writeUTF("TOK-1");
        out.writeLong(0);
        out.writeLong(1);
        out.write(new byte[32]);
        out.writeBoolean(false);
        out.writeBoolean(true);
        out.writeBoolean(false);
        out.writeBoolean(false);
        out.writeInt(2);
        out.write(new byte[]{8, 1});
        // Entry 2: pending=false, removal=false, replyClaimed=true, dismissClaimed=false
        out.writeUTF("k-acked");
        out.writeUTF("com.chat");
        out.writeUTF("PUB-2");
        out.writeUTF("REC-2");
        out.writeUTF("TOK-2");
        out.writeLong(0);
        out.writeLong(2);
        out.write(new byte[32]);
        out.writeBoolean(false);
        out.writeBoolean(false);
        out.writeBoolean(true);
        out.writeBoolean(false);
        out.writeInt(2);
        out.write(new byte[]{8, 2});

        var q = NotificationMirrorQueue.decode(buffer.toByteArray());
        assertEquals(2, q.entries().size());
        assertFalse(q.hasDelivered("k-pending"));
        assertTrue(q.hasDelivered("k-acked"));
        assertTrue(q.entries().get(1).replyClaimed());
        assertTrue(q.entries().get(1).claimedActionIds().isEmpty());

        byte[] v3 = q.encode();
        assertEquals(3, v3[4]);
        var reloaded = NotificationMirrorQueue.decode(v3);
        assertFalse(reloaded.hasDelivered("k-pending"));
        assertTrue(reloaded.hasDelivered("k-acked"));
        assertTrue(reloaded.entries().get(1).replyClaimed());
    }

    @Test
    public void nativeSupplementaryReplyIdentifierTravelsIntactAndIsClaimedOnlyOnce() {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var i = q.entries().get(0).identity();
        String identifier = NotificationMirrorQueue.replyIdentifier(i);
        assertTrue(identifier.length() <= 128);
        byte[] core = new BulletinDistributorCodec.SupplementaryActionRequest(identifier, i.publisherId(), i.recordId(), i.sectionId(), "тест").encode();
        byte[] wire = BulletinDistributorCodec.packWithTrailer(core, UUID.randomUUID(), 4, false, 0);
        var decoded = BulletinActionDecoder.decode(7, false, wire);
        assertEquals(identifier, decoded.identifier());
        assertEquals("тест", decoded.replyText());
        assertTrue(q.claimReply(decoded.publisherId(), decoded.recordId(), decoded.sectionId(), decoded.identifier()));
        assertFalse(restart(q).claimReply(decoded.publisherId(), decoded.recordId(), decoded.sectionId(), decoded.identifier()));
    }

    @Test
    public void supplementaryActionButtonClaimsAtMostOncePerRevision() {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var i = q.entries().get(0).identity();
        String act0 = NotificationMirrorQueue.actionIdentifier(i, 0);
        String act1 = NotificationMirrorQueue.actionIdentifier(i, 1);
        String act2 = NotificationMirrorQueue.actionIdentifier(i, 2);
        String reply = NotificationMirrorQueue.replyIdentifier(i);
        assertEquals(0, NotificationMirrorQueue.parseActionIndex(i, act0));
        assertEquals(-1, NotificationMirrorQueue.parseActionIndex(i, "wrong.id"));

        // Tapping one supplementary action MUST NOT block Reply or other distinct supplementary actions!
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act0));
        q = restart(q);
        assertFalse(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act0));
        assertFalse(q.entries().get(0).replyClaimed());
        assertEquals(Set.of(act0), q.entries().get(0).claimedActionIds());

        // Reply still succeeds after action 0 was claimed, and action 1 & 2 still succeed after Reply!
        assertTrue(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), reply));
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), reply));
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act1));
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act2));
        q = restart(q);
        assertTrue(q.entries().get(0).replyClaimed());
        assertEquals(Set.of(act0, act1, act2), q.entries().get(0).claimedActionIds());
        assertFalse(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act1));
        assertFalse(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act2));

        // New revision resets both replyClaimed and claimedActionIds.
        post(q, 2);
        var next = q.entries().get(0).identity();
        assertFalse(q.entries().get(0).replyClaimed());
        assertTrue(q.entries().get(0).claimedActionIds().isEmpty());
        assertTrue(q.claimAction(next.publisherId(), next.recordId(), next.sectionId(), NotificationMirrorQueue.actionIdentifier(next, 1)));
    }

    @Test
    public void tamperedVersionThreeClaimedActionsOrDeliveredStateFailClosed() throws Exception {
        var q = new NotificationMirrorQueue();
        post(q, 1);
        var i = q.entries().get(0).identity();
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), NotificationMirrorQueue.actionIdentifier(i, 0)));

        // Forge a v3 journal with an invalid foreign claimed action identifier.
        byte[] forgedAction = buildV3Journal(i, false, true, false, false, false, List.of("forged.act.0"));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(forgedAction));

        // Forge a v3 journal with > MAX_SUPPLEMENTARY_ACTIONS claimed IDs.
        byte[] tooManyActions = buildV3Journal(i, false, true, false, false, false, List.of(
                NotificationMirrorQueue.actionIdentifier(i, 0),
                NotificationMirrorQueue.actionIdentifier(i, 1),
                NotificationMirrorQueue.actionIdentifier(i, 2),
                NotificationMirrorQueue.actionIdentifier(i, 0)));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(tooManyActions));

        // Forge a v3 journal with duplicate claimed action IDs.
        byte[] duplicateActions = buildV3Journal(i, false, true, false, false, false, List.of(
                NotificationMirrorQueue.actionIdentifier(i, 0),
                NotificationMirrorQueue.actionIdentifier(i, 0)));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(duplicateActions));

        // Forge a v3 journal with !removal && !pending && !deliveredToWatch (impossible state).
        byte[] impossibleDelivered = buildV3Journal(i, false, false, false, false, false, List.of());
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(impossibleDelivered));
    }

    private static byte[] buildV3Journal(
            NotificationIdentityIndex.Identity i,
            boolean removal, boolean pending, boolean replyClaimed, boolean dismissClaimed,
            boolean deliveredToWatch, List<String> claimedActions) throws Exception {
        var buffer = new ByteArrayOutputStream();
        var out = new DataOutputStream(buffer);
        out.writeInt(0x41574e51);
        out.writeByte(3);
        out.writeInt(1);
        out.writeUTF(i.androidKey());
        out.writeUTF(i.sectionId());
        out.writeUTF(i.publisherId());
        out.writeUTF(i.recordId());
        out.writeUTF(i.replyToken());
        out.writeLong(0);
        out.writeLong(1);
        out.write(new byte[32]);
        out.writeBoolean(removal);
        out.writeBoolean(pending);
        out.writeBoolean(replyClaimed);
        out.writeBoolean(dismissClaimed);
        out.writeBoolean(deliveredToWatch);
        out.writeByte(claimedActions.size());
        for (String id : claimedActions) {
            out.writeUTF(id);
        }
        out.writeInt(2);
        out.write(new byte[]{8, 1});
        return buffer.toByteArray();
    }

    // --- NotificationDeliveryDiagnosticsTest ---

    @Test
    public void defaultCapacityIs20AndEvictsOldestEntriesFifo() {
        var diag = new NotificationDeliveryDiagnostics();
        assertEquals(20, diag.capacity());
        assertEquals(0, diag.size());
        assertTrue(diag.snapshot().isEmpty());

        for (int i = 1; i <= 25; i++) {
            diag.record(1_000L + i, "com.example.app" + i,
                    NotificationDeliveryDiagnostics.EventKind.QUEUED, "ok");
        }

        assertEquals(20, diag.size());
        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals(20, entries.size());
        assertEquals("com.example.app6", entries.get(0).sectionId());
        assertEquals(1_006L, entries.get(0).timestampMs());
        assertEquals("com.example.app25", entries.get(19).sectionId());
        assertEquals(1_025L, entries.get(19).timestampMs());

        diag.clear();
        assertEquals(0, diag.size());
        assertTrue(diag.snapshot().isEmpty());
    }

    @Test
    public void recordsAllSupportedEventKindsAndRejectsInvalidInputs() {
        var diag = new NotificationDeliveryDiagnostics(20);
        int i = 0;
        for (NotificationDeliveryDiagnostics.EventKind kind : NotificationDeliveryDiagnostics.EventKind.values()) {
            diag.record(10_000L + i++, "com.whatsapp", kind, "ok");
        }
        assertEquals(NotificationDeliveryDiagnostics.EventKind.values().length, diag.size());
        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals(NotificationDeliveryDiagnostics.EventKind.values().length, entries.size());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.QUEUED, entries.get(0).kind());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.SNOOZED_FROM_WATCH, entries.get(10).kind());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.IMAGE_ATTACHED, entries.get(11).kind());
        assertEquals(NotificationDeliveryDiagnostics.EventKind.IMAGE_DROPPED, entries.get(12).kind());

        // Negative timestamp clamps to 0.
        diag.record(-42L, "com.whatsapp", NotificationDeliveryDiagnostics.EventKind.APP_ACK, "ok");
        assertEquals(0L, diag.snapshot().get(entries.size()).timestampMs());

        // Null EventKind and invalid capacities fail closed.
        assertThrows(IllegalArgumentException.class,
                () -> diag.record(1L, "com.whatsapp", null, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new NotificationDeliveryDiagnostics(0));
        assertThrows(IllegalArgumentException.class, () -> new NotificationDeliveryDiagnostics(-5));
        assertThrows(IllegalArgumentException.class,
                () -> new NotificationDeliveryDiagnostics(NotificationDeliveryDiagnostics.MAX_CAPACITY + 1));
    }

    @Test
    public void sanitizesSectionIdAndDetailCodeStrictlyWithZeroPiiLeakage() {
        var diag = new NotificationDeliveryDiagnostics();

        // Valid package names and valid short lowercase ASCII machine codes pass through intact.
        diag.record(1L, "com.whatsapp", NotificationDeliveryDiagnostics.EventKind.APP_ACK, "ok");
        diag.record(2L, "org.telegram.messenger", NotificationDeliveryDiagnostics.EventKind.LIGHTS_SUPPRESSED, "quiet");
        diag.record(3L, "com.google.android.gm", NotificationDeliveryDiagnostics.EventKind.EXPIRED, "timeout");
        diag.record(4L, "dev.applewatchandroid.bridge", NotificationDeliveryDiagnostics.EventKind.REJECTED, "legacy_unsupported");
        diag.record(5L, "com.chat.app", NotificationDeliveryDiagnostics.EventKind.FAILED, "retry-2.err_01");

        // PII / free-text / UUIDs / uppercase / oversized strings MUST NEVER enter sectionId or detailCode.
        diag.record(6L, "Alice Smith", NotificationDeliveryDiagnostics.EventKind.QUEUED, "Hello Alice, code 1234");
        diag.record(7L, "123e4567-e89b-12d3-a456-426614174000",
                NotificationDeliveryDiagnostics.EventKind.REPLIED_FROM_WATCH,
                "123e4567-e89b-12d3-a456-426614174000");
        diag.record(8L, "com.chat\nSTOP", NotificationDeliveryDiagnostics.EventKind.ACTION_FROM_WATCH, "MarkRead");
        diag.record(9L, null, NotificationDeliveryDiagnostics.EventKind.DISMISSED_FROM_WATCH, null);
        diag.record(10L, "", NotificationDeliveryDiagnostics.EventKind.FAILED, "");
        diag.record(11L, "com.chat", NotificationDeliveryDiagnostics.EventKind.FAILED, "a".repeat(33));

        List<NotificationDeliveryDiagnostics.Entry> entries = diag.snapshot();
        assertEquals("com.whatsapp", entries.get(0).sectionId());
        assertEquals("ok", entries.get(0).detailCode());
        assertEquals("org.telegram.messenger", entries.get(1).sectionId());
        assertEquals("quiet", entries.get(1).detailCode());
        assertEquals("timeout", entries.get(2).detailCode());
        assertEquals("legacy_unsupported", entries.get(3).detailCode());
        assertEquals("retry-2.err_01", entries.get(4).detailCode());

        assertEquals("unknown", entries.get(5).sectionId());
        assertEquals("invalid", entries.get(5).detailCode());
        assertEquals("unknown", entries.get(6).sectionId());
        assertEquals("invalid", entries.get(6).detailCode());
        assertEquals("unknown", entries.get(7).sectionId());
        assertEquals("invalid", entries.get(7).detailCode());
        assertEquals("unknown", entries.get(8).sectionId());
        assertEquals("none", entries.get(8).detailCode());
        assertEquals("unknown", entries.get(9).sectionId());
        assertEquals("none", entries.get(9).detailCode());
        assertEquals("com.chat", entries.get(10).sectionId());
        assertEquals("invalid", entries.get(10).detailCode());
    }

    @Test
    public void threadSafeUnderConcurrentRecordsSnapshotsAndClears() throws Exception {
        var diag = new NotificationDeliveryDiagnostics();
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Runnable writer = () -> {
                try {
                    start.await();
                    for (int i = 0; i < 500; i++) {
                        diag.record(i, "com.concurrent.app" + (i % 10),
                                NotificationDeliveryDiagnostics.EventKind.QUEUED, "ok");
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            Runnable reader = () -> {
                try {
                    start.await();
                    for (int i = 0; i < 500; i++) {
                        List<NotificationDeliveryDiagnostics.Entry> snap = diag.snapshot();
                        assertTrue(snap.size() <= diag.capacity());
                        for (var entry : snap) {
                            assertNotNull(entry);
                            assertNotNull(entry.sectionId());
                            assertNotNull(entry.kind());
                            assertNotNull(entry.detailCode());
                        }
                        if (i % 100 == 0) {
                            diag.clear();
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            };
            var f1 = pool.submit(writer);
            var f2 = pool.submit(writer);
            var f3 = pool.submit(reader);
            var f4 = pool.submit(reader);
            start.countDown();
            f1.get(15, TimeUnit.SECONDS);
            f2.get(15, TimeUnit.SECONDS);
            f3.get(15, TimeUnit.SECONDS);
            f4.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        if (failure.get() != null) {
            throw new AssertionError("Concurrent diagnostics test failed", failure.get());
        }
        assertTrue(diag.size() <= diag.capacity());
    }

    // --- NotificationMirrorQueueTest ---

    @Test
    public void offlinePostsSurviveRestartWithoutChangingNativeIdentityOrBytes() {
        var original = new NotificationMirrorQueue();
        post(original, "chat-a", 1);
        post(original, "chat-b", 1);
        var q = restart(original);
        assertEquals(2, q.pending().size());
        for (int n = 0; n < 2; n++) {
            assertEquals(original.entries().get(n).identity(), q.entries().get(n).identity());
            assertEquals(original.entries().get(n).revision(), q.entries().get(n).revision());
            assertArrayEquals(original.entries().get(n).payload(), q.entries().get(n).payload());
        }
        assertNotEquals(q.entries().get(0).identity().publisherId(), q.entries().get(1).identity().publisherId());
        assertTrue(q.acknowledge(q.entries().get(0).revision()));
        assertEquals(1, restart(q).pending().size());
    }

    @Test
    public void updatesCoalesceButOldReceiptCannotRetireNewText() {
        var q = new NotificationMirrorQueue();
        post(q, "a", 1);
        var old = q.entries().get(0);
        assertFalse(q.upsert("a", "com.chat", fingerprint(1), i -> {
            throw new AssertionError("same revision re-encoded");
        }));
        post(q, "a", 2);
        var next = q.entries().get(0);
        assertEquals(old.identity().publisherId(), next.identity().publisherId());
        assertEquals(old.identity().recordId(), next.identity().recordId());
        assertNotEquals(old.identity().replyToken(), next.identity().replyToken());
        assertNotEquals(old.revision(), next.revision());
        assertFalse(q.acknowledge(old.revision()));
        assertEquals(1, q.pending().size());
        assertNull(q.matchLights(null, null, old.identity().replyToken()));
        assertEquals(next.identity(), q.matchLights(null, null, next.identity().replyToken()));
    }

    @Test
    public void removalSurvivesRestartAndReusedAndroidKeyGetsNewRecipientIdentity() {
        var q = new NotificationMirrorQueue();
        post(q, "a", 1);
        var old = q.entries().get(0);
        assertTrue(q.remove("a"));
        q = restart(q);
        assertNull(q.match(old.identity().publisherId(), null, "com.chat"));
        var remove = q.entries().get(0);
        var nativeRemove = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(remove.payload());
        assertEquals(old.identity().publisherId(), nativeRemove.publisherBulletinId);
        post(q, "a", 2);
        assertEquals(2, q.pending().size());
        assertNotEquals(old.identity().publisherId(), q.entries().get(1).identity().publisherId());
        assertFalse(q.acknowledge(old.revision()));
        assertTrue(q.acknowledge(remove.revision()));
        assertEquals(1, restart(q).entries().size());
    }

    @Test
    public void acknowledgedActiveIdentityStillAcceptsOnlyItsExactCurrentAction() {
        var q = new NotificationMirrorQueue();
        post(q, "a", 1);
        var i = q.entries().get(0).identity();
        q.acknowledge(q.entries().get(0).revision());
        q = restart(q);
        assertTrue(q.pending().isEmpty());
        assertEquals(i, q.match(i.publisherId(), i.recordId(), "com.chat"));
        assertNull(q.match(i.publisherId(), "another-record", "com.chat"));
        assertNull(q.match(i.publisherId(), null, "another.app"));
    }

    @Test
    public void malformedOrTruncatedSnapshotsNeverProducePartialRecipients() {
        var q = new NotificationMirrorQueue();
        post(q, "a", 1);
        byte[] valid = q.encode();
        for (int n = 0; n < valid.length; n++) {
            final byte[] cut = Arrays.copyOf(valid, n);
            assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(cut));
        }
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(trailing));
        valid[8] = (byte) 255;
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(valid));
    }

    @Test
    public void entryAndByteBoundsRetainPreviousWorkInsteadOfEvictingUnknownReceipts() {
        var q = new NotificationMirrorQueue();
        for (int n = 0; n < NotificationMirrorQueue.MAX_ENTRIES; n++) {
            post(q, "key" + n, 1);
        }
        assertThrows(IllegalStateException.class, () -> post(q, "overflow", 1));
        assertEquals(NotificationMirrorQueue.MAX_ENTRIES, restart(q).pending().size());
        var bytes = new NotificationMirrorQueue();
        int accepted = 0;
        try {
            for (; accepted < 40; accepted++) {
                bytes.upsert("k" + accepted, "com.chat", fingerprint(1), i -> new byte[NotificationMirrorQueue.MAX_PAYLOAD]);
            }
            fail("unbounded byte budget");
        } catch (IllegalArgumentException full) {
            assertTrue(accepted > 0);
        }
        assertEquals(accepted, restart(bytes).entries().size());
        assertTrue(bytes.encode().length <= NotificationMirrorQueue.MAX_BYTES);
    }

    @Test
    public void authenticatedEnvelopeRejectsWrongPairWrongKeyAndTampering() throws Exception {
        var q = new NotificationMirrorQueue();
        post(q, "a", 1);
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        var key = generator.generateKey();
        UUID pair = UUID.randomUUID();
        byte[] plaintext = q.encode();
        byte[] sealed = NotificationMirrorEnvelope.seal(plaintext, key, pair);
        assertArrayEquals(plaintext, NotificationMirrorEnvelope.open(sealed, key, pair));
        assertFalse(Arrays.equals(plaintext, sealed));
        assertThrows(Exception.class, () -> NotificationMirrorEnvelope.open(sealed, key, UUID.randomUUID()));
        var another = generator.generateKey();
        assertThrows(Exception.class, () -> NotificationMirrorEnvelope.open(sealed, another, pair));
        sealed[sealed.length - 1] ^= 1;
        assertThrows(Exception.class, () -> NotificationMirrorEnvelope.open(sealed, key, pair));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorEnvelope.open(new byte[5], key, pair));
    }

    @Test
    public void acknowledgedEntriesAreEvictedLruAtEntryAndByteCapacity() {
        var q = new NotificationMirrorQueue();
        for (int n = 0; n < NotificationMirrorQueue.MAX_ENTRIES; n++) {
            post(q, "k" + n, 1);
            if (n < 5) {
                q.acknowledge(q.entries().get(q.entries().size() - 1).revision());
            }
        }
        String oldestAckedPub = q.entries().get(0).identity().publisherId();
        post(q, "extra", 1);
        assertEquals(NotificationMirrorQueue.MAX_ENTRIES, q.entries().size());
        assertNull(q.match(oldestAckedPub, null, "com.chat"));
        assertTrue(q.hasActive("extra"));

        var bytes = new NotificationMirrorQueue();
        for (int n = 0; n < 15; n++) {
            bytes.upsert("b" + n, "com.chat", fingerprint(n), i -> new byte[NotificationMirrorQueue.MAX_PAYLOAD]);
            bytes.acknowledge(bytes.entries().get(bytes.entries().size() - 1).revision());
        }
        int before = bytes.entries().size();
        assertTrue(before >= 14);
        bytes.upsert("newest", "com.chat", fingerprint(99), i -> new byte[NotificationMirrorQueue.MAX_PAYLOAD]);
        assertTrue(bytes.hasActive("newest"));
        assertTrue(bytes.encode().length <= NotificationMirrorQueue.MAX_BYTES);
    }

    @Test
    public void deliveredToWatchTracksOnlyConfirmedAppAckAcrossUpdatesAndRestarts() {
        var q = new NotificationMirrorQueue();
        post(q, "chat-offline", 1);
        assertTrue(q.hasActive("chat-offline"));
        assertFalse(q.hasDelivered("chat-offline"));

        // Offline update before any APP_ACK must keep deliveredToWatch=false so callers still emit UPDATE_TYPE_ADD.
        post(q, "chat-offline", 2);
        q = restart(q);
        assertTrue(q.hasActive("chat-offline"));
        assertFalse(q.hasDelivered("chat-offline"));
        assertEquals(1, q.pending().size());

        // Confirming APP_ACK sets deliveredToWatch=true durably.
        assertTrue(q.acknowledge(q.entries().get(0).revision()));
        q = restart(q);
        assertTrue(q.hasActive("chat-offline"));
        assertTrue(q.hasDelivered("chat-offline"));
        assertTrue(q.pending().isEmpty());

        // Subsequent update preserves deliveredToWatch=true even while pending so callers emit UPDATE_TYPE_MODIFY.
        post(q, "chat-offline", 3);
        q = restart(q);
        assertTrue(q.hasActive("chat-offline"));
        assertTrue(q.hasDelivered("chat-offline"));
        assertEquals(1, q.pending().size());

        // Removal clears active/delivered state and a reused key starts fresh as undelivered.
        assertTrue(q.remove("chat-offline"));
        assertFalse(q.hasActive("chat-offline"));
        assertFalse(q.hasDelivered("chat-offline"));
        post(q, "chat-offline", 4);
        assertTrue(q.hasActive("chat-offline"));
        assertFalse(q.hasDelivered("chat-offline"));
    }

    @Test
    public void discardActiveRemovesLocallyWithoutOutboundRemoveBulletin() {
        var q = new NotificationMirrorQueue();
        post(q, "watch-dismissed", 1);
        String pubId = q.activePublisherId("watch-dismissed");
        assertNotNull(pubId);
        assertTrue(q.acknowledge(q.entries().get(0).revision()));
        assertTrue(q.pending().isEmpty());

        assertTrue(q.discardActive("watch-dismissed"));
        assertFalse(q.hasActive("watch-dismissed"));
        assertNull(q.activePublisherId("watch-dismissed"));
        assertTrue("discardActive must not queue an outbound REMOVE_BULLETIN", q.pending().isEmpty());
        assertTrue(q.entries().isEmpty());
        assertFalse(q.discardActive("watch-dismissed"));

        q = restart(q);
        assertTrue(q.entries().isEmpty());
        post(q, "watch-dismissed", 2);
        assertNotEquals(pubId, q.activePublisherId("watch-dismissed"));
    }

    // --- NotificationRelayPolicyTest ---

    @Test
    public void unknownApplicationsAreForwardedWithoutNameGuessing() {
        var policy = new NotificationRelayPolicy(true, Set.of());
        assertTrue(policy.allows("org.example.messenger"));
        assertTrue(policy.allows("com.example.bank"));
        assertFalse(policy.allows("android"));
        assertFalse(policy.allows(null));
    }

    @Test
    public void disablingIsExactAndGlobalPauseWins() {
        var policy = new NotificationRelayPolicy(true, Set.of("org.example.chat"));
        assertFalse(policy.allows("org.example.chat"));
        assertTrue(policy.allows("org.example.chat.beta"));
        assertFalse(new NotificationRelayPolicy(false, Set.of()).allows("org.example.chat.beta"));
    }

    @Test
    public void policyCannotBeChangedByMutatingItsInput() {
        var blocked = new HashSet<String>();
        var policy = new NotificationRelayPolicy(true, blocked);
        blocked.add("org.example.chat");
        assertTrue(policy.allows("org.example.chat"));
    }

    @Test
    public void invalidAndOversizedPoliciesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(true, Set.of("bad\npackage")));
        var blocked = new HashSet<String>();
        for (int i = 0; i <= NotificationRelayPolicy.MAX_APPS; i++) {
            blocked.add("org.example.app" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(true, blocked));
    }

    @Test
    public void onlyWhenScreenOffSuppressesWhilePhoneInteractiveUnlocked() {
        var policy = new NotificationRelayPolicy(true, Set.of(), true);
        assertTrue(policy.onlyWhenScreenOff());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, policy.screenOnMode());
        assertFalse(policy.shouldDeliverQuietlyWhenUnlocked(true));
        assertFalse(policy.allows("org.example.chat", true));
        assertTrue(policy.allows("org.example.chat", false));

        var always = new NotificationRelayPolicy(true, Set.of(), false);
        assertFalse(always.onlyWhenScreenOff());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, always.screenOnMode());
        assertTrue(always.allows("org.example.chat", true));
        assertFalse(always.shouldDeliverQuietlyWhenUnlocked(true));
    }

    @Test
    public void threeModeScreenOnPolicyHandlesAlwaysDeliverQuietlyAndSkip() {
        var always = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true);
        assertEquals(0, NotificationRelayPolicy.ScreenOnMode.ALWAYS.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, NotificationRelayPolicy.ScreenOnMode.fromCode(0));
        assertFalse(always.onlyWhenScreenOff());
        assertTrue(always.allows("org.example.chat", true));
        assertFalse(always.shouldDeliverQuietlyWhenUnlocked(true));

        var quiet = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, false);
        assertEquals(1, NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, NotificationRelayPolicy.ScreenOnMode.fromCode(1));
        assertFalse(quiet.onlyWhenScreenOff());
        assertFalse(quiet.includeImages());
        assertTrue(quiet.allows("org.example.chat", true));
        assertTrue(quiet.allows("org.example.chat", false));
        assertTrue(quiet.shouldDeliverQuietlyWhenUnlocked(true));
        assertFalse(quiet.shouldDeliverQuietlyWhenUnlocked(false));

        var skip = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.SKIP, true);
        assertEquals(2, NotificationRelayPolicy.ScreenOnMode.SKIP.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, NotificationRelayPolicy.ScreenOnMode.fromCode(2));
        assertTrue(skip.onlyWhenScreenOff());
        assertFalse(skip.allows("org.example.chat", true));
        assertTrue(skip.allows("org.example.chat", false));
        assertFalse(skip.shouldDeliverQuietlyWhenUnlocked(true));

        assertThrows(IllegalArgumentException.class, () -> NotificationRelayPolicy.ScreenOnMode.fromCode(-1));
        assertThrows(IllegalArgumentException.class, () -> NotificationRelayPolicy.ScreenOnMode.fromCode(3));
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(
                true, Set.of(), (NotificationRelayPolicy.ScreenOnMode) null, true));
    }

    @Test
    public void mirrorDndDefaultsToFalseAndPreservesAllPolicyFields() {
        assertFalse(new NotificationRelayPolicy(true, Set.of()).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(true, Set.of(), true).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(true, Set.of(), false, false).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, true).mirrorDnd());

        var mirroring = new NotificationRelayPolicy(
                true,
                Set.of("org.example.blocked"),
                NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY,
                false,
                true);
        assertTrue(mirroring.mirrorDnd());
        assertFalse(mirroring.includeImages());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, mirroring.screenOnMode());
        assertFalse(mirroring.allows("org.example.blocked"));
        assertTrue(mirroring.allows("org.example.chat"));

        var notMirroring = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true, false);
        assertFalse(notMirroring.mirrorDnd());
    }

    // --- NotificationTextContentTest ---

    @Test
    public void expandedAndInboxStylesRetainTheirContent() {
        assertEquals("Full message", NotificationTextContent.select("Title", null, "Full message", "Summary", null, null, null).body());
        assertEquals("one\ntwo", NotificationTextContent.select("Title", null, null, "Summary", "one\ntwo", null, null).body());
    }

    @Test
    public void latestConversationMessageIncludesSenderWithoutOldHistory() {
        var content = NotificationTextContent.select("SenderName", "Account", "Chat", null, "3 messages", null, "Alex", "Hello 📨");
        assertEquals("Chat", content.title());
        assertEquals("Account", content.subtitle());
        assertEquals("Alex: Hello 📨", content.body());
        assertEquals("Hello", NotificationTextContent.select(null, null, null, null, null, "Alex", "Hello").body());
        var direct = NotificationTextContent.select("Alex", "Alex", null, null, null, "Alex", "Ping");
        assertNull(direct.subtitle());
        assertEquals("Ping", direct.body());
    }

    @Test
    public void emptyContentAndFallbacksAreExplicit() {
        assertTrue(NotificationTextContent.select(null, null, null, null, null, null, null).empty());
        assertEquals("Fallback", NotificationTextContent.select(" ", "Fallback", null, "Body", null, null, null).title());
    }

    @Test
    public void utf8BoundsDoNotSplitEmojiOrNonAsciiText() {
        assertEquals("A😀", NotificationTextContent.limitUtf8("A😀B", 5));
        assertEquals("A", NotificationTextContent.limitUtf8("A😀B", 4));
        var content = NotificationTextContent.select("Я".repeat(4096), null, "😀".repeat(16384), null, null, null, null);
        assertEquals(4096, content.title().getBytes(StandardCharsets.UTF_8).length);
        assertEquals(16384, content.body().getBytes(StandardCharsets.UTF_8).length);
    }
}
