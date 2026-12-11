package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.Assert.*;

public class NotificationActionClaimTest {
    private static void post(NotificationMirrorQueue q, int revision) {
        byte[] fingerprint = new byte[32]; Arrays.fill(fingerprint, (byte) revision);
        q.upsert("chat-a", "com.chat", fingerprint, identity -> new byte[]{8, (byte) revision});
    }
    private static NotificationMirrorQueue restart(NotificationMirrorQueue q) {
        return NotificationMirrorQueue.decode(q.encode());
    }
    @Test public void oldCardCannotExecuteActionAgainstUpdatedAndroidPendingIntent() {
        var q = new NotificationMirrorQueue(); post(q, 1); var old = q.entries().get(0).identity();
        String oldAction = NotificationMirrorQueue.replyIdentifier(old);
        post(q, 2); var current = q.entries().get(0).identity();
        assertEquals(old.publisherId(), current.publisherId());
        assertNotEquals(oldAction, NotificationMirrorQueue.replyIdentifier(current));
        assertFalse(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), oldAction));
        assertFalse(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), current.publisherId() + ".reply"));
        assertTrue(q.claimReply(current.publisherId(), current.recordId(), current.sectionId(), NotificationMirrorQueue.replyIdentifier(current)));
    }
    @Test public void replyClaimSurvivesTransportReceiptProcessRestartAndUncertainAndroidOutcome() {
        var q = new NotificationMirrorQueue(); post(q, 1); var entry = q.entries().get(0); var i = entry.identity();
        String action = NotificationMirrorQueue.replyIdentifier(i);
        assertTrue(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.acknowledge(entry.revision())); q = restart(q);
        // Even if Android effect/receipt is unknown, restart cannot invoke the same PendingIntent twice.
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.entries().get(0).replyClaimed());
        assertFalse(q.entries().get(0).pending());
        post(q, 2); var next = q.entries().get(0).identity();
        assertTrue(q.claimReply(next.publisherId(), next.recordId(), next.sectionId(), NotificationMirrorQueue.replyIdentifier(next)));
    }
    @Test public void invalidRecipientDoesNotConsumeValidActionAndDismissReplayStaysClaimedAcrossUpdates() {
        var q = new NotificationMirrorQueue(); post(q, 1); var i = q.entries().get(0).identity();
        String action = NotificationMirrorQueue.replyIdentifier(i);
        assertFalse(q.claimReply(i.publisherId(), "other-record", i.sectionId(), action));
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), "other.app", action));
        assertFalse(q.claimDismiss("unknown", null, i.sectionId()));
        assertTrue(q.claimDismiss(i.publisherId(), i.recordId(), i.sectionId()));
        q = restart(q); post(q, 2);
        assertFalse(q.claimDismiss(i.publisherId(), i.recordId(), i.sectionId()));
        assertTrue(q.remove("chat-a")); post(q, 3); var replacement = q.entries().get(1).identity();
        assertNotEquals(i.publisherId(), replacement.publisherId());
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), action));
        assertTrue(q.claimDismiss(replacement.publisherId(), replacement.recordId(), replacement.sectionId()));
    }
    @Test public void fixedVersionOneFixtureMigratesWithoutLosingPendingWorkOrIds() {
        // Frozen pre-345 journal format; not emitted by the current serializer.
        byte[] v1 = HexFormat.of().parseHex("41574e5101000000010001610008636f6d2e63686174000350554200035245430005544f4b454e"
                + "00000000000000000000000000000001"
                + "0000000000000000000000000000000000000000000000000000000000000000"
                + "0001000000020801");
        var q = NotificationMirrorQueue.decode(v1); var e = q.entries().get(0);
        assertEquals("a", e.identity().androidKey()); assertEquals("PUB", e.identity().publisherId());
        assertEquals(new UUID(0, 1), e.revision()); assertTrue(e.pending());
        assertFalse(e.replyClaimed()); assertFalse(e.dismissClaimed());
        assertArrayEquals(new byte[]{8, 1}, e.payload());
        byte[] migrated = q.encode(); assertEquals(3, migrated[4]);
        assertEquals(e.identity(), NotificationMirrorQueue.decode(migrated).entries().get(0).identity());
        assertFalse(NotificationMirrorQueue.decode(migrated).hasDelivered("a"));
        migrated[4] = 4;
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(migrated));
    }

    @Test public void fixedVersionTwoFixtureMigratesLosslesslyToVersionThree() throws Exception {
        // Construct a frozen v2 journal with two entries: one pending (not delivered), one acked (delivered).
        var buffer = new java.io.ByteArrayOutputStream();
        var out = new java.io.DataOutputStream(buffer);
        out.writeInt(0x41574e51);
        out.writeByte(2); // v2
        out.writeInt(2);
        // Entry 1: pending=true, removal=false, replyClaimed=false, dismissClaimed=false
        out.writeUTF("k-pending"); out.writeUTF("com.chat"); out.writeUTF("PUB-1");
        out.writeUTF("REC-1"); out.writeUTF("TOK-1");
        out.writeLong(0); out.writeLong(1);
        out.write(new byte[32]);
        out.writeBoolean(false); out.writeBoolean(true); out.writeBoolean(false); out.writeBoolean(false);
        out.writeInt(2); out.write(new byte[]{8, 1});
        // Entry 2: pending=false, removal=false, replyClaimed=true, dismissClaimed=false
        out.writeUTF("k-acked"); out.writeUTF("com.chat"); out.writeUTF("PUB-2");
        out.writeUTF("REC-2"); out.writeUTF("TOK-2");
        out.writeLong(0); out.writeLong(2);
        out.write(new byte[32]);
        out.writeBoolean(false); out.writeBoolean(false); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(2); out.write(new byte[]{8, 2});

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
    @Test public void nativeSupplementaryReplyIdentifierTravelsIntactAndIsClaimedOnlyOnce() {
        var q = new NotificationMirrorQueue(); post(q, 1); var i = q.entries().get(0).identity();
        String identifier = NotificationMirrorQueue.replyIdentifier(i); assertTrue(identifier.length() <= 128);
        byte[] core = new BulletinDistributorCodec.SupplementaryActionRequest(identifier, i.publisherId(), i.recordId(), i.sectionId(), "тест").encode();
        byte[] wire = BulletinDistributorCodec.packWithTrailer(core, UUID.randomUUID(), 4, false, 0);
        var decoded = BulletinActionDecoder.decode(7, false, wire);
        assertEquals(identifier, decoded.identifier()); assertEquals("тест", decoded.replyText());
        assertTrue(q.claimReply(decoded.publisherId(), decoded.recordId(), decoded.sectionId(), decoded.identifier()));
        assertFalse(restart(q).claimReply(decoded.publisherId(), decoded.recordId(), decoded.sectionId(), decoded.identifier()));
    }

    @Test public void supplementaryActionButtonClaimsAtMostOncePerRevision() {
        var q = new NotificationMirrorQueue(); post(q, 1); var i = q.entries().get(0).identity();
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
        assertEquals(java.util.Set.of(act0), q.entries().get(0).claimedActionIds());

        // Reply still succeeds after action 0 was claimed, and action 1 & 2 still succeed after Reply!
        assertTrue(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), reply));
        assertFalse(q.claimReply(i.publisherId(), i.recordId(), i.sectionId(), reply));
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act1));
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act2));
        q = restart(q);
        assertTrue(q.entries().get(0).replyClaimed());
        assertEquals(java.util.Set.of(act0, act1, act2), q.entries().get(0).claimedActionIds());
        assertFalse(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act1));
        assertFalse(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), act2));

        // New revision resets both replyClaimed and claimedActionIds.
        post(q, 2); var next = q.entries().get(0).identity();
        assertFalse(q.entries().get(0).replyClaimed());
        assertTrue(q.entries().get(0).claimedActionIds().isEmpty());
        assertTrue(q.claimAction(next.publisherId(), next.recordId(), next.sectionId(), NotificationMirrorQueue.actionIdentifier(next, 1)));
    }

    @Test public void tamperedVersionThreeClaimedActionsOrDeliveredStateFailClosed() throws Exception {
        var q = new NotificationMirrorQueue(); post(q, 1); var i = q.entries().get(0).identity();
        assertTrue(q.claimAction(i.publisherId(), i.recordId(), i.sectionId(), NotificationMirrorQueue.actionIdentifier(i, 0)));

        // Forge a v3 journal with an invalid foreign claimed action identifier.
        byte[] forgedAction = buildV3Journal(i, false, true, false, false, false, java.util.List.of("forged.act.0"));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(forgedAction));

        // Forge a v3 journal with > MAX_SUPPLEMENTARY_ACTIONS claimed IDs.
        byte[] tooManyActions = buildV3Journal(i, false, true, false, false, false, java.util.List.of(
                NotificationMirrorQueue.actionIdentifier(i, 0),
                NotificationMirrorQueue.actionIdentifier(i, 1),
                NotificationMirrorQueue.actionIdentifier(i, 2),
                NotificationMirrorQueue.actionIdentifier(i, 0)));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(tooManyActions));

        // Forge a v3 journal with duplicate claimed action IDs.
        byte[] duplicateActions = buildV3Journal(i, false, true, false, false, false, java.util.List.of(
                NotificationMirrorQueue.actionIdentifier(i, 0),
                NotificationMirrorQueue.actionIdentifier(i, 0)));
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(duplicateActions));

        // Forge a v3 journal with !removal && !pending && !deliveredToWatch (impossible state).
        byte[] impossibleDelivered = buildV3Journal(i, false, false, false, false, false, java.util.List.of());
        assertThrows(IllegalArgumentException.class, () -> NotificationMirrorQueue.decode(impossibleDelivered));
    }

    private static byte[] buildV3Journal(
            NotificationIdentityIndex.Identity i,
            boolean removal, boolean pending, boolean replyClaimed, boolean dismissClaimed,
            boolean deliveredToWatch, java.util.List<String> claimedActions) throws Exception {
        var buffer = new java.io.ByteArrayOutputStream();
        var out = new java.io.DataOutputStream(buffer);
        out.writeInt(0x41574e51);
        out.writeByte(3);
        out.writeInt(1);
        out.writeUTF(i.androidKey()); out.writeUTF(i.sectionId()); out.writeUTF(i.publisherId());
        out.writeUTF(i.recordId()); out.writeUTF(i.replyToken());
        out.writeLong(0); out.writeLong(1);
        out.write(new byte[32]);
        out.writeBoolean(removal); out.writeBoolean(pending);
        out.writeBoolean(replyClaimed); out.writeBoolean(dismissClaimed);
        out.writeBoolean(deliveredToWatch);
        out.writeByte(claimedActions.size());
        for (String id : claimedActions) out.writeUTF(id);
        out.writeInt(2); out.write(new byte[]{8, 1});
        return buffer.toByteArray();
    }
}
