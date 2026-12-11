package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.Assert.*;

public class BulletinNativeActionTest {
    @Test public void removalUsesNativeFieldsAndRejectsPartialOrUnboundedIdentity() {
        byte[] fixture = hex("0a055055422d4112055245432d411a08636f6d2e63686174");
        var remove = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(fixture);
        assertEquals("PUB-A", remove.publisherBulletinId);
        assertEquals("REC-A", remove.recordId);
        assertEquals("com.chat", remove.sectionId);
        assertArrayEquals(fixture, remove.encode());
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(hex("1a08636f6d2e63686174")));
        var tooLong = new BulletinDistributorCodec.RemoveBulletinRequest("A".repeat(129), "REC-A", "com.chat");
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(tooLong.encode()));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(hex("0aff")));
    }
    private static byte[] hex(String value) { return HexFormat.of().parseHex(value); }
    private static byte[] pack(byte[] value) {
        return BulletinDistributorCodec.packWithTrailer(value, UUID.fromString("00000000-0000-0000-0000-000000000001"), 3, false, 2);
    }

    @Test public void nativeLightsFieldsHaveBooleanAndPublisherMatchId() {
        // PB fields1 bool,2 publisherMatchID,3 phoneSectionID,4 double,5 replyToken.
        byte[] payload = hex("080112055055422d411a08636f6d2e6368617421000000000000f03f2a05544f4b2d41");
        var value = BulletinDistributorCodec.DidPlayLightsAndSirens.decode(payload);
        assertEquals(Boolean.TRUE, value.didPlay);
        assertEquals("PUB-A", value.publisherMatchId);
        assertEquals("com.chat", value.sectionId);
        assertEquals(1.0, value.dateSeconds, 0);
        assertEquals("TOK-A", value.replyToken);
        assertEquals(9, BulletinDistributorCodec.TYPE_DID_PLAY_LIGHTS_AND_SIRENS);
        assertEquals(14, BulletinDistributorCodec.TYPE_SET_SECTION_SUBTYPE_ICON);
        assertNull(BulletinActionDecoder.decode(14, false, pack(payload)));
        assertNull(BulletinActionDecoder.decode(9, true, pack(payload)));
        payload[1] = 0;
        assertEquals(Boolean.FALSE, BulletinActionDecoder.decode(9, false, pack(payload)).played());
        assertNull(BulletinDistributorCodec.DidPlayLightsAndSirens.decode(new byte[0]).didPlay);
    }

    @Test public void plistlibFixtureDecodesUnicodeReplyThroughNativeActionInfoField4() {
        // Independent Python plistlib fixture, not produced by the codec under test.
        byte[] payload = hex("0a057265706c7912055055422d411a055245432d412208636f6d2e636861742a8b0122880162706c6973743030d101025f101075736572526573706f6e7365496e666fd103045f102c5549557365724e6f74696669636174696f6e416374696f6e526573706f6e73655479706564546578744b657969041f044004380432043504420020d83ddc4b080b1e21500000000000000101000000000000000500000000000000000000000000000063");
        var action = BulletinActionDecoder.decode(7, false, pack(payload));
        assertEquals("Привет 👋", action.replyText());
        assertEquals("PUB-A", action.publisherId());
        assertEquals("REC-A", action.recordId());
        assertEquals("com.chat", action.sectionId());
        assertEquals("reply", action.identifier());
    }

    @Test public void fakeLegacyTextAndRawUtf8AreNeverReplies() {
        byte[] fake = hex("0a057265706c7912055055422d411a055245432d412208636f6d2e636861742a070a0568656c6c6f");
        assertNull(BulletinDistributorCodec.SupplementaryActionRequest.decode(fake).replyText);
        assertNull(BulletinActionDecoder.decode(7, false, pack(fake)));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(hex("2a0568656c6c6f")));
    }

    @Test public void nonReplySupplementaryActionWithoutInfoDecodesAsAction() {
        byte[] core = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, false).encode();
        var action = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(core));
        assertNotNull(action);
        assertEquals(BulletinActionDecoder.Kind.ACTION, action.kind());
        assertEquals("PUB-A.act.0.TOK-A", action.identifier());
        assertNull(action.replyText());
    }

    @Test public void malformedWireSizesTagsAndDuplicateFlagsFailClosed() {
        String[] invalid = {"00", "0802", "08010800", "0a0161", "120450", "21ff", "1201ff", "80", "0899999999999999999999", "1dff"};
        for (String value : invalid) assertThrows(value, IllegalArgumentException.class,
                () -> BulletinDistributorCodec.DidPlayLightsAndSirens.decode(hex(value)));
    }

    @Test public void missingOrDamagedTrailerCannotExecuteActions() {
        byte[] payload = hex("0a055055422d4112055245432d411a08636f6d2e63686174");
        assertThrows(IllegalArgumentException.class, () -> BulletinActionDecoder.decode(8, false, payload));
        byte[] packed = pack(payload);
        var action = BulletinActionDecoder.decode(8, false, packed);
        assertEquals(BulletinActionDecoder.Kind.DISMISS, action.kind());
        byte[] copy = packed.clone();
        BulletinActionDecoder.decode(8, false, packed);
        assertArrayEquals(copy, packed); // Ownership stays with IPC caller.
        packed[packed.length - 1] = 0x7f;
        assertThrows(IllegalArgumentException.class, () -> BulletinActionDecoder.decode(8, false, packed));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.Trailer.decode(hex("0801220101")));
    }

    @Test public void nonReplySupplementaryActionWithValidActionInfoDecodesAsAction() {
        // Real watchOS BLTActionTypeFactory populates field 5 (actionInfo) whenever action.context is non-nil.
        var base = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, true);

        byte[] emptyDictContext = base.encodeWithContext(java.util.Map.of());
        var decodedEmpty = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(emptyDictContext));
        assertNotNull(decodedEmpty);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedEmpty.kind());
        assertEquals("PUB-A.act.0.TOK-A", decodedEmpty.identifier());
        assertNull(decodedEmpty.replyText());

        byte[] nonReplyContext = base.encodeWithContext(java.util.Map.of(
                "source", "watchOS",
                "userResponseInfo", java.util.Map.of("otherKey", 1L)));
        var decodedNonReply = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(nonReplyContext));
        assertNotNull(decodedNonReply);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedNonReply.kind());
        assertEquals("PUB-A.act.0.TOK-A", decodedNonReply.identifier());

        // Valid empty BLTPBActionInformation submessage (0 bytes in field 5) also decodes as ACTION.
        byte[] emptyActionInfo = concat(base.encodeWithContext(null), new byte[]{0x2a, 0x00});
        var decodedZeroLen = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(emptyActionInfo));
        assertNotNull(decodedZeroLen);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedZeroLen.kind());
    }

    @Test public void replyOnlyIdentifierOrEmptyTypedTextOrCorruptActionInfoNeverBecomesAction() {
        // Reply-only identifier without typed text fails closed (never degrades to Kind.ACTION).
        var replyNoInfo = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.reply.TOK-A", "PUB-A", "REC-A", "com.chat", null, false);
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(replyNoInfo.encode())));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(replyNoInfo.encodeWithContext(java.util.Map.of()))));

        // Empty UIUserNotificationActionResponseTypedTextKey fails closed (not REPLY and not ACTION).
        var emptyReply = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", "");
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(emptyReply.encode())));

        // Corrupt protobuf inside field 5 fails closed (null in decoder, throws in codec).
        byte[] baseNoInfo = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, false).encode();
        byte[] corruptProtoInfo = concat(baseNoInfo, hex("2a0568656c6c6f"));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(corruptProtoInfo));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(corruptProtoInfo)));

        // Corrupt bplist inside field 4 of actionInfo fails closed (null in decoder, throws in codec).
        byte[] corruptBplistInfo = concat(baseNoInfo, hex("2a07220562706c6973"));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(corruptBplistInfo));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(corruptBplistInfo)));

        // Non-Map bplist root inside field 4 fails closed (null in decoder).
        byte[] listBplist = AppleBinaryPropertyList.encode(java.util.List.of("not-a-dict"));
        byte[] field4 = new byte[2 + listBplist.length];
        field4[0] = 0x22;
        field4[1] = (byte) listBplist.length;
        System.arraycopy(listBplist, 0, field4, 2, listBplist.length);
        byte[] field5 = new byte[2 + field4.length];
        field5[0] = 0x2a;
        field5[1] = (byte) field4.length;
        System.arraycopy(field4, 0, field5, 2, field4.length);
        byte[] nonMapContext = concat(baseNoInfo, field5);
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, pack(nonMapContext)));
    }

    @Test public void watchAcknowledgeSnoozeAndRemoveBulletinActionsDecodeAndValidate() {
        // Type 5: BLTPBHandleAcknowledgeActionRequest (with and without valid actionInfo)
        byte[] ackNoInfo = new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-5", "REC-5", "com.chat").encode();
        var ackAction = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, pack(ackNoInfo));
        assertNotNull(ackAction);
        assertEquals(BulletinActionDecoder.Kind.ACKNOWLEDGE, ackAction.kind());
        assertEquals("PUB-5", ackAction.publisherId());
        assertEquals("REC-5", ackAction.recordId());
        assertEquals("com.chat", ackAction.sectionId());

        byte[] ackWithInfo = new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-5", "REC-5", "com.chat")
                .encode(java.util.Map.of("origin", "watch"));
        var ackWithInfoDecoded = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, pack(ackWithInfo));
        assertNotNull(ackWithInfoDecoded);
        assertEquals(BulletinActionDecoder.Kind.ACKNOWLEDGE, ackWithInfoDecoded.kind());

        byte[] ackCorruptInfo = concat(ackNoInfo, hex("220568656c6c6f"));
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, pack(ackCorruptInfo)));

        // Type 6: BLTPBHandleSnoozeActionRequest (with and without valid actionInfo)
        byte[] snoozeBytes = new BulletinDistributorCodec.SnoozeActionRequest("PUB-6", "REC-6", "com.calendar")
                .encode(java.util.Map.of());
        var snoozeAction = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false, pack(snoozeBytes));
        assertNotNull(snoozeAction);
        assertEquals(BulletinActionDecoder.Kind.SNOOZE, snoozeAction.kind());
        assertEquals("PUB-6", snoozeAction.publisherId());
        assertEquals("REC-6", snoozeAction.recordId());
        assertEquals("com.calendar", snoozeAction.sectionId());

        byte[] snoozeNoInfo = new BulletinDistributorCodec.SnoozeActionRequest("PUB-6", "REC-6", "com.calendar").encode();
        byte[] snoozeCorruptInfo = concat(snoozeNoInfo, hex("22070a0568656c6c6f"));
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false, pack(snoozeCorruptInfo)));

        // Type 10: BLTPBRemoveBulletinRequest (Watch -> Phone uses type 10, NOT Phone -> Watch type 2!)
        byte[] removeBytes = new BulletinDistributorCodec.RemoveBulletinRequest("PUB-10", "REC-10", "com.chat").encode();
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_BULLETIN, false, pack(removeBytes)));
        var removeAction = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, false, pack(removeBytes));
        assertNotNull(removeAction);
        assertEquals(BulletinActionDecoder.Kind.REMOVE_BULLETIN, removeAction.kind());
        assertEquals("PUB-10", removeAction.publisherId());
        assertEquals("REC-10", removeAction.recordId());
        assertEquals("com.chat", removeAction.sectionId());
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, true, pack(removeBytes)));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
