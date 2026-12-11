package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class BulletinDistributorCodecTest {

    @Test public void modernImageFileMatchesNativeMetadataAndKeepsTextActions() throws Exception {
        verifyImageTransfer(true);
        verifyImageTransfer(false);
    }

    private void verifyImageTransfer(boolean resumable) throws Exception {
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var action = new BulletinDistributorCodec.TextInputAction("reply-id", "Reply");
        var bulletin = new BulletinDistributorCodec.Bulletin("image-fixture", "com.example.photos", "Photos",
                "Picture", null, "Three colored blocks", "publisher-id", "record-id", "token", true, 2, 1000)
                .withImage(png).withTextInputAction(action);
        byte[] original = new BulletinDistributorCodec.BulletinRequest(bulletin, true, 1000, 0).encode();
        var session = new BulletinTransportSession();
        try (var transfer = BulletinDistributorCodec.prepareImageTransfer(original, session, resumable)) {
            assertNotNull(transfer);
            byte[] header = transfer.resource();
            assertEquals(resumable, header[0] == 1);
            if (resumable) try (var gzip = new java.util.zip.GZIPInputStream(
                    new java.io.ByteArrayInputStream(header, 1, header.length - 1))) { header = gzip.readAllBytes(); }
            var values = (java.util.Map<?, ?>) AppleBinaryPropertyList.decode(header);
            var metadata = (java.util.Map<?, ?>) values.get("ids-message-resource-transfer-metadata");
            // Watch10 BLTPBFileURLMetaData rejects a resource without transport data under "t".
            assertEquals(java.util.Set.of("t", "x"), metadata.keySet());
            var transport = BulletinDistributorCodec.Trailer.decode((byte[]) metadata.get("t"));
            assertEquals(1, transport.sequence);
            assertEquals(session.localId(), transport.sessionId);
            assertEquals(Integer.valueOf(1), transport.state);
            assertTrue(transport.flag);
            var cardTransport = BulletinDistributorCodec.splitTrailer(session.wrap(transfer.request())).trailer;
            assertEquals(2, cardTransport.sequence);
            assertEquals(transport.sessionId, cardTransport.sessionId);
            metadata = (java.util.Map<?, ?>) metadata.get("x");
            assertEquals(1, ((Number) metadata.get("BLTFileURLType")).intValue());
            assertEquals("com.example.photos--publisher-id", metadata.get("BLTFileURLKey"));
            assertEquals(java.util.Set.of("BLTFileURLType", "BLTFileURLKey"), metadata.keySet());
            assertEquals(png.length, ((Number) values.get("ids-message-resource-transfer-total-bytes")).intValue());
            byte[] data = (byte[]) values.get("ids-message-resource-transfer-data");
            if (resumable) assertArrayEquals(png, data);
            else {
                assertEquals(0, java.nio.ByteBuffer.wrap(data).getLong());
                assertArrayEquals(png, java.util.Arrays.copyOfRange(data, 8, data.length));
            }
            double expires = ((Number) values.get("ids-message-resource-transfer-expiry-date")).doubleValue() + 978307200.0;
            assertTrue(expires > System.currentTimeMillis() / 1000.0 + 55);
            var decoded = BulletinDistributorCodec.BulletinRequest.decode(transfer.request()).bulletin;
            assertEquals("Picture", decoded.title); assertEquals("Three colored blocks", decoded.messageTitle);
            assertEquals("publisher-id", decoded.publisherBulletinId); assertTrue(decoded.image() == null);
            String wire = java.util.HexFormat.of().formatHex(transfer.request());
            assertTrue(wire.contains(java.util.HexFormat.of().formatHex(action.encode())));
            assertTrue(wire.contains(java.util.HexFormat.of().formatHex(
                    ("file://" + values.get("ids-message-resource-transfer-url")).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }
        byte[] textOnly = BridgeIpcDispatcher.getInstance().createBulletinPayload("Text", "Body", "pkg", "Name", true);
        assertTrue(BulletinDistributorCodec.prepareImageTransfer(textOnly, session, true) == null);
        assertEquals(3, BulletinDistributorCodec.splitTrailer(session.wrap(textOnly)).trailer.sequence);
    }

    @Test public void nativeInlineImageFieldsSurviveDurableMirrorWithoutChangingIdentity() {
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var queue = new NotificationMirrorQueue();
        byte[] fingerprint = new byte[32]; fingerprint[0] = 1;
        queue.upsert("image-key", "com.example.weather", fingerprint, identity -> dispatcher.createBulletinPayload(
                "Forecast", null, "Rain image", "com.example.weather", "My Weather", true, true, 0,
                identity.publisherId(), identity.recordId(), identity.replyToken(), null, java.util.List.of(), png));
        var restored = NotificationMirrorQueue.decode(queue.encode());
        var entry = restored.entries().get(0);
        var decoded = BulletinDistributorCodec.BulletinRequest.decode(entry.payload()).bulletin;
        assertEquals("My Weather", decoded.sectionDisplayName);
        assertEquals(entry.identity().publisherId(), decoded.publisherBulletinId);
        assertArrayEquals(png, decoded.image());
        // Native iOS17 writer uses field8=data, field27=image1, field28=updated1.
        String hex = java.util.HexFormat.of().formatHex(decoded.encode());
        assertTrue(hex.contains("42" + Integer.toHexString(png.length) + java.util.HexFormat.of().formatHex(png) + "d80101e00101"));
        var textOnly = BulletinDistributorCodec.BulletinRequest.decode(BulletinDistributorCodec.withoutImage(entry.payload()));
        assertNull(textOnly.bulletin.image());
        assertEquals(decoded.publisherBulletinId, textOnly.bulletin.publisherBulletinId);
        byte[] copy = decoded.image(); copy[0] = 0;
        assertArrayEquals(png, decoded.image());
        assertThrows(IllegalArgumentException.class, () -> decoded.withImage(new byte[65_537]));
        assertThrows(IllegalArgumentException.class, () -> decoded.withImage(new byte[8]));
        restored.destroy(); queue.destroy();
    }

    @Test
    public void testBulletinEncodeDecode() {
        long now = System.currentTimeMillis();
        BulletinDistributorCodec.Bulletin b = new BulletinDistributorCodec.Bulletin(
                "msg-1234",
                "org.telegram.messenger",
                "Telegram",
                "Alice",
                "Chat",
                "Hello from Android to Apple Watch!",
                "pub-1234",
                "rec-1234",
                "reply-token-xyz",
                true,
                2,
                now);

        byte[] encoded = b.encode();
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);

        BulletinDistributorCodec.Bulletin decoded = BulletinDistributorCodec.Bulletin.decode(encoded);
        assertEquals("msg-1234", decoded.bulletinId);
        assertEquals("org.telegram.messenger", decoded.sectionId);
        assertEquals("Telegram", decoded.sectionDisplayName);
        assertEquals("Alice", decoded.title);
        assertEquals("Hello from Android to Apple Watch!", decoded.messageTitle);
        assertEquals("pub-1234", decoded.publisherBulletinId);
        assertEquals("rec-1234", decoded.recordId);
        assertEquals(true, decoded.includesSound);
        assertEquals(2, decoded.soundAlertType);
    }

    @Test
    public void testBulletinRequestWithTrailerPacking() {
        BulletinDistributorCodec.Bulletin b = new BulletinDistributorCodec.Bulletin(
                "bulletin-1",
                "com.apple.MobileSMS",
                "Messages",
                "Bob",
                null,
                "Are you ready?",
                "bulletin-1",
                "bulletin-1",
                null,
                true,
                2,
                System.currentTimeMillis());

        BulletinDistributorCodec.BulletinRequest req =
                new BulletinDistributorCodec.BulletinRequest(b, true, System.currentTimeMillis(), 1);

        byte[] reqBytes = req.encode();
        UUID session = UUID.randomUUID();

        byte[] packed = BulletinDistributorCodec.packWithTrailer(reqBytes, session, 42, true, 1);
        assertTrue(packed.length > reqBytes.length + 18);

        BulletinDistributorCodec.MessageAndTrailer split = BulletinDistributorCodec.splitTrailer(packed);
        assertNotNull(split.messagePayload);
        assertNotNull(split.trailer);

        assertEquals(42, split.trailer.sequence);
        assertEquals(true, split.trailer.flag);
        assertEquals(session, split.trailer.sessionId);
        assertEquals(Integer.valueOf(1), split.trailer.state);

        BulletinDistributorCodec.BulletinRequest decodedReq =
                BulletinDistributorCodec.BulletinRequest.decode(split.messagePayload);
        assertNotNull(decodedReq.bulletin);
        assertEquals("Bob", decodedReq.bulletin.title);
        assertEquals("Are you ready?", decodedReq.bulletin.messageTitle);
        assertTrue(decodedReq.shouldPlayLightsAndSirens);
        assertEquals(1, decodedReq.updateType);
    }

    @Test
    public void testDismissActionRequest() {
        BulletinDistributorCodec.DismissActionRequest dismiss =
                new BulletinDistributorCodec.DismissActionRequest("pub-555", "rec-555", "org.telegram.messenger");

        byte[] encoded = dismiss.encode();
        BulletinDistributorCodec.DismissActionRequest decoded =
                BulletinDistributorCodec.DismissActionRequest.decode(encoded);

        assertEquals("pub-555", decoded.publisherBulletinId);
        assertEquals("rec-555", decoded.recordId);
        assertEquals("org.telegram.messenger", decoded.sectionId);
    }

    @Test
    public void testSupplementaryActionRequestWithReply() {
        BulletinDistributorCodec.SupplementaryActionRequest reply =
                new BulletinDistributorCodec.SupplementaryActionRequest(
                        "reply-action",
                        "pub-888",
                        "rec-888",
                        "com.whatsapp",
                        "Yes, arriving in 5 minutes!");

        byte[] encoded = reply.encode();
        BulletinDistributorCodec.SupplementaryActionRequest decoded =
                BulletinDistributorCodec.SupplementaryActionRequest.decode(encoded);

        assertEquals("reply-action", decoded.identifier);
        assertEquals("pub-888", decoded.publisherBulletinId);
        assertEquals("rec-888", decoded.recordId);
        assertEquals("com.whatsapp", decoded.sectionId);
        assertEquals("Yes, arriving in 5 minutes!", decoded.replyText);
    }

    @Test
    public void testBulletinActionsTurnsOnDisplayAndSectionInfoRoundTrip() {
        BulletinDistributorCodec.Bulletin b = new BulletinDistributorCodec.Bulletin(
                "b-actions",
                "org.telegram.messenger",
                "Telegram",
                "Alice",
                "Group",
                "Ping",
                "pub-1",
                "rec-1",
                "tok-1",
                false,
                2,
                1_700_000_000_000L)
                .withTurnsOnDisplay(false)
                .withFeed(10)
                .withSectionSubtype(3)
                .withTextInputAction(new BulletinDistributorCodec.TextInputAction("reply-id", "Reply", "Send"))
                .addSupplementaryAction(new BulletinDistributorCodec.SupplementaryAction("act-0", "Mark read", false))
                .addSupplementaryAction(new BulletinDistributorCodec.SupplementaryAction("act-1", "Delete", true));
        BulletinDistributorCodec.Bulletin decoded = BulletinDistributorCodec.Bulletin.decode(b.encode());
        assertFalse(decoded.includesSound);
        assertFalse(decoded.turnsOnDisplay());
        assertEquals(10, decoded.feed());
        assertEquals(3, decoded.sectionSubtype());
        assertNotNull(decoded.textInputAction());
        assertEquals("reply-id", decoded.textInputAction().identifier());
        assertEquals(2, decoded.supplementaryActions().size());
        assertEquals("Mark read", decoded.supplementaryActions().get(0).title());
        assertFalse(decoded.supplementaryActions().get(0).destructive());
        assertEquals("Delete", decoded.supplementaryActions().get(1).title());
        assertTrue(decoded.supplementaryActions().get(1).destructive());

        byte[] invalidTrailerPayload = new byte[]{10, 5, 1, 2, 3, 4, 5, 4, 0};
        BulletinDistributorCodec.MessageAndTrailer split = BulletinDistributorCodec.splitTrailer(invalidTrailerPayload);
        assertNull(split.trailer);
        assertArrayEquals(invalidTrailerPayload, split.messagePayload);

        var icon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(3, new byte[]{1, 2, 3, 4}, true)));
        var req = new BulletinDistributorCodec.SetSectionInfoRequest(
                new BulletinDistributorCodec.SectionInfo("org.telegram.messenger", "Telegram", true, icon));
        byte[] encoded = req.encode();
        var parsed = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(encoded);
        assertEquals("org.telegram.messenger", parsed.sectionInfo().sectionId());
        assertEquals("Telegram", parsed.sectionInfo().displayName());
        assertTrue(parsed.sectionInfo().allowsNotifications());
        assertNotNull(parsed.sectionInfo().icon());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, parsed.sectionInfo().icon().variants().get(0).imageData());
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(new byte[0]));
    }

    @Test
    public void verifiedBulletinExtendedFieldsRoundTripAndSurviveImageTransforms() {
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var avatar = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(19, png, false)));
        var sender = new BulletinDistributorCodec.Contact(
                "+15551234567", 2, "WhatsApp", "Alice", "cn-alice", "Alice Smith",
                true, Boolean.FALSE, "custom-alice");
        var recipient = new BulletinDistributorCodec.Contact(
                "bob@example.com", 1, "WhatsApp", "Bob", null, null,
                false, Boolean.TRUE, null);
        var context = new BulletinDistributorCodec.CommunicationContext(
                "chat-thread-1",
                "com.whatsapp",
                "whatsapp://chat/42".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "Family Chat",
                sender,
                List.of(recipient),
                "https://example.invalid/media/1".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                Boolean.TRUE,
                Boolean.FALSE,
                Boolean.TRUE,
                2,
                "person.2.fill",
                Boolean.TRUE,
                1,
                List.of(0, 1));

        var bulletin = new BulletinDistributorCodec.Bulletin(
                "b-ext", "com.whatsapp", "WhatsApp", "Alice", "Family Chat", "See photo",
                "pub-ext", "rec-ext", "tok-ext", true, 2, 1_735_000_000_000L)
                .withImage(png)
                .withPublicationDate(1_735_000_000.5)
                .withDismissalId("dismiss-42")
                .withThreadId("thread-42")
                .withSuppressDelayForForwardedBulletins(true)
                .withIcon(avatar)
                .withInterruptionLevel(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE)
                .withCommunicationContext(context)
                .withHasSubordinateIcon(true);

        byte[] reqBytes = new BulletinDistributorCodec.BulletinRequest(bulletin, true, 1_735_000_000_000L, 0).encode();
        BulletinDistributorCodec.Bulletin decoded = BulletinDistributorCodec.BulletinRequest.decode(reqBytes).bulletin;
        assertExtendedBulletinFields(decoded, png);
        assertArrayEquals(png, decoded.image());

        // withoutImage() must preserve EVERY extended field faithfully.
        byte[] stripped = BulletinDistributorCodec.withoutImage(reqBytes);
        BulletinDistributorCodec.Bulletin withoutImg = BulletinDistributorCodec.BulletinRequest.decode(stripped).bulletin;
        assertNull(withoutImg.image());
        assertExtendedBulletinFields(withoutImg, png);

        // prepareImageTransfer() (both resumable modes) must preserve EVERY extended field faithfully.
        for (boolean resumable : new boolean[]{true, false}) {
            try (var transfer = BulletinDistributorCodec.prepareImageTransfer(
                    reqBytes, new BulletinTransportSession(), resumable)) {
                assertNotNull(transfer);
                BulletinDistributorCodec.Bulletin transferred =
                        BulletinDistributorCodec.BulletinRequest.decode(transfer.request()).bulletin;
                assertNull(transferred.image());
                assertExtendedBulletinFields(transferred, png);
            }
        }

        // Validation guards fail closed.
        assertThrows(IllegalArgumentException.class, () -> bulletin.withPublicationDate(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withPublicationDate(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withInterruptionLevel(-1));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withInterruptionLevel(4));
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.Contact(
                null, -1, null, null, null, null, false, null, null));
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.CommunicationContext(
                null, " ", null, null, null, List.of(), null, null, null, null, null, null, null, null, List.of()));
    }

    private static void assertExtendedBulletinFields(BulletinDistributorCodec.Bulletin b, byte[] png) {
        assertEquals(Double.valueOf(1_735_000_000.5), b.publicationDate());
        assertEquals("dismiss-42", b.dismissalId());
        assertEquals("thread-42", b.threadId());
        assertTrue(b.suppressDelayForForwardedBulletins());
        assertNotNull(b.icon());
        assertEquals(1, b.icon().variants().size());
        assertEquals(19, b.icon().variants().get(0).format());
        assertFalse(b.icon().variants().get(0).precomposed());
        assertArrayEquals(png, b.icon().variants().get(0).imageData());
        assertEquals(Integer.valueOf(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE), b.interruptionLevel());
        assertTrue(b.hasSubordinateIcon());
        var ctx = b.communicationContext();
        assertNotNull(ctx);
        assertEquals("chat-thread-1", ctx.identifier());
        assertEquals("com.whatsapp", ctx.bundleIdentifier());
        assertArrayEquals("whatsapp://chat/42".getBytes(java.nio.charset.StandardCharsets.UTF_8), ctx.associatedObjectUriData());
        assertEquals("Family Chat", ctx.displayName());
        assertNotNull(ctx.sender());
        assertEquals("+15551234567", ctx.sender().handle());
        assertEquals(2, ctx.sender().handleType());
        assertEquals("WhatsApp", ctx.sender().serviceName());
        assertEquals("Alice", ctx.sender().displayName());
        assertEquals("cn-alice", ctx.sender().cnContactIdentifier());
        assertEquals("Alice Smith", ctx.sender().cnContactFullname());
        assertTrue(ctx.sender().cnContactIdentifierSuggested());
        assertEquals(Boolean.FALSE, ctx.sender().displayNameSuggested());
        assertEquals("custom-alice", ctx.sender().customIdentifier());
        assertEquals(1, ctx.recipients().size());
        assertEquals("bob@example.com", ctx.recipients().get(0).handle());
        assertEquals(Boolean.TRUE, ctx.recipients().get(0).displayNameSuggested());
        assertArrayEquals("https://example.invalid/media/1".getBytes(java.nio.charset.StandardCharsets.UTF_8), ctx.contentUrlData());
        assertEquals(Boolean.TRUE, ctx.mentionsCurrentUser());
        assertEquals(Boolean.FALSE, ctx.notifyRecipientAnyway());
        assertEquals(Boolean.TRUE, ctx.replyToCurrentUser());
        assertEquals(Integer.valueOf(2), ctx.recipientCount());
        assertEquals("person.2.fill", ctx.imageName());
        assertEquals(Boolean.TRUE, ctx.systemImage());
        assertEquals(Integer.valueOf(1), ctx.capability());
        assertEquals(List.of(0, 1), ctx.capabilities());
    }

    @Test
    public void raisedSectionIconAndSectionInfoBoundsSupportMultiVariantWatchPngs() {
        assertEquals(65_536, BulletinDistributorCodec.SectionIconVariant.MAX_IMAGE_BYTES);
        assertEquals(131_072, BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES);

        byte[] largeVariant = new byte[65_536];
        largeVariant[0] = (byte) 0x89;
        largeVariant[1] = 'P';
        largeVariant[2] = 'N';
        largeVariant[3] = 'G';
        byte[] smallVariant = new byte[40_000];
        smallVariant[0] = (byte) 0x89;

        var multiIcon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(30, largeVariant, false),
                new BulletinDistributorCodec.SectionIconVariant(28, smallVariant, false)));
        var req = new BulletinDistributorCodec.SetSectionInfoRequest(
                new BulletinDistributorCodec.SectionInfo("com.whatsapp", "WhatsApp", true, multiIcon));
        byte[] encoded = req.encode();
        assertTrue(encoded.length > 105_000 && encoded.length <= BulletinDistributorCodec.SetSectionInfoRequest.MAX_BYTES);
        var decoded = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(encoded);
        assertEquals(2, decoded.sectionInfo().icon().variants().size());
        assertEquals(30, decoded.sectionInfo().icon().variants().get(0).format());
        assertFalse(decoded.sectionInfo().icon().variants().get(0).precomposed());
        assertEquals(65_536, decoded.sectionInfo().icon().variants().get(0).imageData().length);

        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SectionIconVariant(30, new byte[65_537], false).encode());
        var oversizedIcon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(30, largeVariant, false),
                new BulletinDistributorCodec.SectionIconVariant(28, largeVariant, false)));
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetSectionInfoRequest(
                        new BulletinDistributorCodec.SectionInfo("com.whatsapp", "WhatsApp", true, oversizedIcon)).encode());
    }
}
