package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.Test;

public final class BulletinCodecsAndActionsTest {

    private static final UUID SETTINGS_SESSION = UUID.fromString("00000000-0000-0000-0000-000000000042");

    private static byte[] packAction(byte[] value) {
        return BulletinDistributorCodec.packWithTrailer(
                value, UUID.fromString("00000000-0000-0000-0000-000000000001"), 3, false, 2);
    }

    private static byte[] packSettings(byte[] core) {
        return BulletinDistributorCodec.packWithTrailer(core, SETTINGS_SESSION, 5, false, 0);
    }

    // --- BulletinDistributorCodecTest ---

    @Test
    public void modernImageFileMatchesNativeMetadataAndKeepsTextActions() throws Exception {
        verifyImageTransfer(true);
        verifyImageTransfer(false);
    }

    private void verifyImageTransfer(boolean resumable) throws Exception {
        byte[] png = Base64.getDecoder().decode(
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
            if (resumable) {
                try (var gzip = new GZIPInputStream(new ByteArrayInputStream(header, 1, header.length - 1))) {
                    header = gzip.readAllBytes();
                }
            }
            var values = (Map<?, ?>) AppleBinaryPropertyList.decode(header);
            var metadata = (Map<?, ?>) values.get("ids-message-resource-transfer-metadata");
            // Watch10 BLTPBFileURLMetaData rejects a resource without transport data under "t".
            assertEquals(Set.of("t", "x"), metadata.keySet());
            var transport = BulletinDistributorCodec.Trailer.decode((byte[]) metadata.get("t"));
            assertEquals(1, transport.sequence);
            assertEquals(session.localId(), transport.sessionId);
            assertEquals(Integer.valueOf(1), transport.state);
            assertTrue(transport.flag);
            var cardTransport = BulletinDistributorCodec.splitTrailer(session.wrap(transfer.request())).trailer;
            assertEquals(2, cardTransport.sequence);
            assertEquals(transport.sessionId, cardTransport.sessionId);
            metadata = (Map<?, ?>) metadata.get("x");
            assertEquals(1, ((Number) metadata.get("BLTFileURLType")).intValue());
            assertEquals("com.example.photos--publisher-id", metadata.get("BLTFileURLKey"));
            assertEquals(Set.of("BLTFileURLType", "BLTFileURLKey"), metadata.keySet());
            assertEquals(png.length, ((Number) values.get("ids-message-resource-transfer-total-bytes")).intValue());
            byte[] data = (byte[]) values.get("ids-message-resource-transfer-data");
            if (resumable) {
                assertArrayEquals(png, data);
            } else {
                assertEquals(0, ByteBuffer.wrap(data).getLong());
                assertArrayEquals(png, Arrays.copyOfRange(data, 8, data.length));
            }
            double expires = ((Number) values.get("ids-message-resource-transfer-expiry-date")).doubleValue() + 978307200.0;
            assertTrue(expires > System.currentTimeMillis() / 1000.0 + 55);
            var decoded = BulletinDistributorCodec.BulletinRequest.decode(transfer.request()).bulletin;
            assertEquals("Picture", decoded.title);
            assertEquals("Three colored blocks", decoded.messageTitle);
            assertEquals("publisher-id", decoded.publisherBulletinId);
            assertNull(decoded.image());
            assertEquals(resumable, transfer.compressed());
            assertNotNull("Native attachmentID must accompany file URL transfers",
                    decoded.attachmentId());
            assertTrue("resource URL must use the attachmentID",
                    ((String) values.get("ids-message-resource-transfer-url"))
                            .contains(decoded.attachmentId()));
            assertEquals(decoded.attachmentId(),
                    BulletinDistributorCodec.BulletinRequest.decode(
                            BulletinDistributorCodec.BulletinRequest.decode(transfer.request()).encode())
                            .bulletin.attachmentId());
            String wire = BridgeTestBytes.toHex(transfer.request());
            assertTrue(wire.contains(BridgeTestBytes.toHex(action.encode())));
            assertTrue(wire.contains(BridgeTestBytes.toHex(
                    ("file://" + values.get("ids-message-resource-transfer-url")).getBytes(StandardCharsets.UTF_8))));
        }
        byte[] textOnly = BridgeIpcDispatcher.getInstance().createBulletinPayload("Text", "Body", "pkg", "Name", true);
        assertNull(BulletinDistributorCodec.prepareImageTransfer(textOnly, session, true));
        assertEquals(3, BulletinDistributorCodec.splitTrailer(session.wrap(textOnly)).trailer.sequence);
    }

    @Test
    public void nativeInlineImageFieldsSurviveDurableMirrorWithoutChangingIdentity() {
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZV0sAAAAASUVORK5CYII=");
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var queue = new NotificationMirrorQueue();
        byte[] fingerprint = new byte[32];
        fingerprint[0] = 1;
        queue.upsert("image-key", "com.example.weather", fingerprint, identity -> dispatcher.createBulletinPayload(
                "Forecast", null, "Rain image", "com.example.weather", "My Weather", true, true, 0,
                identity.publisherId(), identity.recordId(), identity.replyToken(), null, List.of(), png));
        var restored = NotificationMirrorQueue.decode(queue.encode());
        var entry = restored.entries().get(0);
        var decoded = BulletinDistributorCodec.BulletinRequest.decode(entry.payload()).bulletin;
        assertEquals("My Weather", decoded.sectionDisplayName);
        assertEquals(entry.identity().publisherId(), decoded.publisherBulletinId);
        assertArrayEquals(png, decoded.image());
        // Native iOS17 writer uses field8=data, field27=image1, field28=updated1.
        String hex = BridgeTestBytes.toHex(decoded.encode());
        assertTrue(hex.contains("42" + Integer.toHexString(png.length) + BridgeTestBytes.toHex(png) + "d80101e00101"));
        var textOnly = BulletinDistributorCodec.BulletinRequest.decode(BulletinDistributorCodec.withoutImage(entry.payload()));
        assertNull(textOnly.bulletin.image());
        assertEquals(decoded.publisherBulletinId, textOnly.bulletin.publisherBulletinId);
        byte[] copy = decoded.image();
        copy[0] = 0;
        assertArrayEquals(png, decoded.image());
        assertThrows(IllegalArgumentException.class, () -> decoded.withImage(new byte[65_537]));
        assertThrows(IllegalArgumentException.class, () -> decoded.withImage(new byte[8]));
        restored.destroy();
        queue.destroy();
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
        byte[] png = Base64.getDecoder().decode(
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
                "whatsapp://chat/42".getBytes(StandardCharsets.UTF_8),
                "Family Chat",
                sender,
                List.of(recipient),
                "https://example.invalid/media/1".getBytes(StandardCharsets.UTF_8),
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
                .withAttachmentId("attach-42")
                .withSuppressDelayForForwardedBulletins(true)
                .withIcon(avatar)
                .withInterruptionLevel(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE)
                .withCommunicationContext(context)
                .withHasSubordinateIcon(true);

        byte[] reqBytes = new BulletinDistributorCodec.BulletinRequest(bulletin, true, 1_735_000_000_000L, 0).encode();
        BulletinDistributorCodec.Bulletin decoded = BulletinDistributorCodec.BulletinRequest.decode(reqBytes).bulletin;
        assertExtendedBulletinFields(decoded, png, "attach-42");
        assertArrayEquals(png, decoded.image());

        // withoutImage() must clear both the image and its attachment ID while preserving other fields.
        byte[] stripped = BulletinDistributorCodec.withoutImage(reqBytes);
        BulletinDistributorCodec.Bulletin withoutImg = BulletinDistributorCodec.BulletinRequest.decode(stripped).bulletin;
        assertNull(withoutImg.image());
        assertExtendedBulletinFields(withoutImg, png, null);

        // prepareImageTransfer() (both resumable modes) must preserve EVERY extended field faithfully.
        for (boolean resumable : new boolean[]{true, false}) {
            try (var transfer = BulletinDistributorCodec.prepareImageTransfer(
                    reqBytes, new BulletinTransportSession(), resumable)) {
                assertNotNull(transfer);
                BulletinDistributorCodec.Bulletin transferred =
                        BulletinDistributorCodec.BulletinRequest.decode(transfer.request()).bulletin;
                assertNull(transferred.image());
                assertExtendedBulletinFields(transferred, png, "attach-42");
            }
        }

        // Validation guards fail closed.
        for (String invalidAttachmentId : new String[]{"", ".", "..", "a..b", "..photo", "photo.",
                "../escape", "a/b", "a\\b", "a b", "a?b", "a#b", "a%b", "a\u0000b", "a".repeat(129)}) {
            assertThrows("Invalid attachment ID must be rejected: " + invalidAttachmentId,
                    IllegalArgumentException.class,
                    () -> bulletin.withAttachmentId(invalidAttachmentId));
        }
        assertThrows(IllegalArgumentException.class, () -> bulletin.withPublicationDate(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withPublicationDate(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withInterruptionLevel(-1));
        assertThrows(IllegalArgumentException.class, () -> bulletin.withInterruptionLevel(4));
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.Contact(
                null, -1, null, null, null, null, false, null, null));
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.CommunicationContext(
                null, " ", null, null, null, List.of(), null, null, null, null, null, null, null, null, List.of()));
    }

    @Test
    public void oversizedImageTransferFailsBeforeConsumingBulletinSequence() throws Exception {
        byte[] image = new byte[65_536];
        new java.util.Random(471).nextBytes(image);
        image[0] = (byte) 0xff;
        image[1] = (byte) 0xd8;
        java.util.Random random = new java.util.Random(7);
        StringBuilder largeSectionId = new StringBuilder(30_000);
        for (int i = 0; i < 30_000; i++) {
            largeSectionId.append((char) ('a' + random.nextInt(26)));
        }
        var bulletin = new BulletinDistributorCodec.Bulletin(
                "b-oversized", largeSectionId.toString(), "Chat", "Title", null, "Body",
                "pub-big", "rec-big", "tok-big", true, 2, 1_735_000_000_000L)
                .withImage(image);
        byte[] request = new BulletinDistributorCodec.BulletinRequest(
                bulletin, true, 1_735_000_000_000L, 0).encode();
        BulletinTransportSession transport = new BulletinTransportSession();
        int before = bulletinSequence(transport);
        assertThrows(IllegalArgumentException.class,
                () -> BulletinDistributorCodec.prepareImageTransfer(request, transport, true));
        assertEquals(before, bulletinSequence(transport));
        assertThrows(IllegalArgumentException.class,
                () -> BulletinDistributorCodec.prepareImageTransfer(request, transport, false));
        assertEquals(before, bulletinSequence(transport));
    }

    private static int bulletinSequence(BulletinTransportSession transport) throws Exception {
        java.lang.reflect.Field field = BulletinTransportSession.class.getDeclaredField("sequence");
        field.setAccessible(true);
        return field.getInt(transport);
    }

    private static void assertExtendedBulletinFields(
            BulletinDistributorCodec.Bulletin b, byte[] png, String expectedAttachmentId) {
        assertEquals(Double.valueOf(1_735_000_000.5), b.publicationDate());
        assertEquals("dismiss-42", b.dismissalId());
        assertEquals("thread-42", b.threadId());
        assertEquals(expectedAttachmentId, b.attachmentId());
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
        assertArrayEquals("whatsapp://chat/42".getBytes(StandardCharsets.UTF_8), ctx.associatedObjectUriData());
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
        assertArrayEquals("https://example.invalid/media/1".getBytes(StandardCharsets.UTF_8), ctx.contentUrlData());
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

    // --- BulletinNativeActionTest ---

    @Test
    public void removalUsesNativeFieldsAndRejectsPartialOrUnboundedIdentity() {
        byte[] fixture = BridgeTestBytes.hex("0a055055422d4112055245432d411a08636f6d2e63686174");
        var remove = BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(fixture);
        assertEquals("PUB-A", remove.publisherBulletinId);
        assertEquals("REC-A", remove.recordId);
        assertEquals("com.chat", remove.sectionId);
        assertArrayEquals(fixture, remove.encode());
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(BridgeTestBytes.hex("1a08636f6d2e63686174")));
        var tooLong = new BulletinDistributorCodec.RemoveBulletinRequest("A".repeat(129), "REC-A", "com.chat");
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(tooLong.encode()));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveBulletinRequest.decodeExact(BridgeTestBytes.hex("0aff")));
    }

    @Test
    public void nativeLightsFieldsHaveBooleanAndPublisherMatchId() {
        // PB fields1 bool,2 publisherMatchID,3 phoneSectionID,4 double,5 replyToken.
        byte[] payload = BridgeTestBytes.hex("080112055055422d411a08636f6d2e6368617421000000000000f03f2a05544f4b2d41");
        var value = BulletinDistributorCodec.DidPlayLightsAndSirens.decode(payload);
        assertEquals(Boolean.TRUE, value.didPlay);
        assertEquals("PUB-A", value.publisherMatchId);
        assertEquals("com.chat", value.sectionId);
        assertEquals(1.0, value.dateSeconds, 0);
        assertEquals("TOK-A", value.replyToken);
        assertEquals(9, BulletinDistributorCodec.TYPE_DID_PLAY_LIGHTS_AND_SIRENS);
        assertEquals(14, BulletinDistributorCodec.TYPE_SET_SECTION_SUBTYPE_ICON);
        assertNull(BulletinActionDecoder.decode(14, false, packAction(payload)));
        assertNull(BulletinActionDecoder.decode(9, true, packAction(payload)));
        payload[1] = 0;
        assertEquals(Boolean.FALSE, BulletinActionDecoder.decode(9, false, packAction(payload)).played());
        assertNull(BulletinDistributorCodec.DidPlayLightsAndSirens.decode(new byte[0]).didPlay);
    }

    @Test
    public void plistlibFixtureDecodesUnicodeReplyThroughNativeActionInfoField4() {
        // Independent Python plistlib fixture, not produced by the codec under test.
        byte[] payload = BridgeTestBytes.hex("0a057265706c7912055055422d411a055245432d412208636f6d2e636861742a8b0122880162706c6973743030d101025f101075736572526573706f6e7365496e666fd103045f102c5549557365724e6f74696669636174696f6e416374696f6e526573706f6e73655479706564546578744b657969041f044004380432043504420020d83ddc4b080b1e21500000000000000101000000000000000500000000000000000000000000000063");
        var action = BulletinActionDecoder.decode(7, false, packAction(payload));
        assertEquals("Привет 👋", action.replyText());
        assertEquals("PUB-A", action.publisherId());
        assertEquals("REC-A", action.recordId());
        assertEquals("com.chat", action.sectionId());
        assertEquals("reply", action.identifier());
    }

    @Test
    public void fakeLegacyTextAndRawUtf8AreNeverReplies() {
        byte[] fake = BridgeTestBytes.hex("0a057265706c7912055055422d411a055245432d412208636f6d2e636861742a070a0568656c6c6f");
        assertNull(BulletinDistributorCodec.SupplementaryActionRequest.decode(fake).replyText);
        assertNull(BulletinActionDecoder.decode(7, false, packAction(fake)));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(BridgeTestBytes.hex("2a0568656c6c6f")));
    }

    @Test
    public void nonReplySupplementaryActionWithoutInfoDecodesAsAction() {
        byte[] core = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, false).encode();
        var action = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(core));
        assertNotNull(action);
        assertEquals(BulletinActionDecoder.Kind.ACTION, action.kind());
        assertEquals("PUB-A.act.0.TOK-A", action.identifier());
        assertNull(action.replyText());
    }

    @Test
    public void malformedWireSizesTagsAndDuplicateFlagsFailClosed() {
        String[] invalid = {"00", "0802", "08010800", "0a0161", "120450", "21ff", "1201ff", "80", "0899999999999999999999", "1dff"};
        for (String value : invalid) {
            assertThrows(value, IllegalArgumentException.class,
                    () -> BulletinDistributorCodec.DidPlayLightsAndSirens.decode(BridgeTestBytes.hex(value)));
        }
    }

    @Test
    public void missingOrDamagedTrailerCannotExecuteActions() {
        byte[] payload = BridgeTestBytes.hex("0a055055422d4112055245432d411a08636f6d2e63686174");
        assertThrows(IllegalArgumentException.class, () -> BulletinActionDecoder.decode(8, false, payload));
        byte[] packed = packAction(payload);
        var action = BulletinActionDecoder.decode(8, false, packed);
        assertEquals(BulletinActionDecoder.Kind.DISMISS, action.kind());
        byte[] copy = packed.clone();
        BulletinActionDecoder.decode(8, false, packed);
        assertArrayEquals(copy, packed); // Ownership stays with IPC caller.
        packed[packed.length - 1] = 0x7f;
        assertThrows(IllegalArgumentException.class, () -> BulletinActionDecoder.decode(8, false, packed));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.Trailer.decode(BridgeTestBytes.hex("0801220101")));
    }

    @Test
    public void nonReplySupplementaryActionWithValidActionInfoDecodesAsAction() {
        // Real watchOS BLTActionTypeFactory populates field 5 (actionInfo) whenever action.context is non-nil.
        var base = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, true);

        byte[] emptyDictContext = base.encodeWithContext(Map.of());
        var decodedEmpty = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(emptyDictContext));
        assertNotNull(decodedEmpty);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedEmpty.kind());
        assertEquals("PUB-A.act.0.TOK-A", decodedEmpty.identifier());
        assertNull(decodedEmpty.replyText());

        byte[] nonReplyContext = base.encodeWithContext(Map.of(
                "source", "watchOS",
                "userResponseInfo", Map.of("otherKey", 1L)));
        var decodedNonReply = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(nonReplyContext));
        assertNotNull(decodedNonReply);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedNonReply.kind());
        assertEquals("PUB-A.act.0.TOK-A", decodedNonReply.identifier());

        // Valid empty BLTPBActionInformation submessage (0 bytes in field 5) also decodes as ACTION.
        byte[] emptyActionInfo = BridgeTestBytes.concat(base.encodeWithContext(null), new byte[]{0x2a, 0x00});
        var decodedZeroLen = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(emptyActionInfo));
        assertNotNull(decodedZeroLen);
        assertEquals(BulletinActionDecoder.Kind.ACTION, decodedZeroLen.kind());
    }

    @Test
    public void replyOnlyIdentifierOrEmptyTypedTextOrCorruptActionInfoNeverBecomesAction() {
        // Reply-only identifier without typed text fails closed (never degrades to Kind.ACTION).
        var replyNoInfo = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.reply.TOK-A", "PUB-A", "REC-A", "com.chat", null, false);
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(replyNoInfo.encode())));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(replyNoInfo.encodeWithContext(Map.of()))));

        // Empty UIUserNotificationActionResponseTypedTextKey fails closed (not REPLY and not ACTION).
        var emptyReply = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", "");
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(emptyReply.encode())));

        // Corrupt protobuf inside field 5 fails closed (null in decoder, throws in codec).
        byte[] baseNoInfo = new BulletinDistributorCodec.SupplementaryActionRequest(
                "PUB-A.act.0.TOK-A", "PUB-A", "REC-A", "com.chat", null, false).encode();
        byte[] corruptProtoInfo = BridgeTestBytes.concat(baseNoInfo, BridgeTestBytes.hex("2a0568656c6c6f"));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(corruptProtoInfo));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(corruptProtoInfo)));

        // Corrupt bplist inside field 4 of actionInfo fails closed (null in decoder, throws in codec).
        byte[] corruptBplistInfo = BridgeTestBytes.concat(baseNoInfo, BridgeTestBytes.hex("2a07220562706c6973"));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SupplementaryActionRequest.decode(corruptBplistInfo));
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(corruptBplistInfo)));

        // Non-Map bplist root inside field 4 fails closed (null in decoder).
        byte[] listBplist = AppleBinaryPropertyList.encode(List.of("not-a-dict"));
        byte[] field4 = new byte[2 + listBplist.length];
        field4[0] = 0x22;
        field4[1] = (byte) listBplist.length;
        System.arraycopy(listBplist, 0, field4, 2, listBplist.length);
        byte[] field5 = new byte[2 + field4.length];
        field5[0] = 0x2a;
        field5[1] = (byte) field4.length;
        System.arraycopy(field4, 0, field5, 2, field4.length);
        byte[] nonMapContext = BridgeTestBytes.concat(baseNoInfo, field5);
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_SUPPLEMENTARY_ACTION, false, packAction(nonMapContext)));
    }

    @Test
    public void watchAcknowledgeSnoozeAndRemoveBulletinActionsDecodeAndValidate() {
        // Type 5: BLTPBHandleAcknowledgeActionRequest (with and without valid actionInfo)
        byte[] ackNoInfo = new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-5", "REC-5", "com.chat").encode();
        var ackAction = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, packAction(ackNoInfo));
        assertNotNull(ackAction);
        assertEquals(BulletinActionDecoder.Kind.ACKNOWLEDGE, ackAction.kind());
        assertEquals("PUB-5", ackAction.publisherId());
        assertEquals("REC-5", ackAction.recordId());
        assertEquals("com.chat", ackAction.sectionId());

        byte[] ackWithInfo = new BulletinDistributorCodec.AcknowledgeActionRequest("PUB-5", "REC-5", "com.chat")
                .encode(Map.of("origin", "watch"));
        var ackWithInfoDecoded = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, packAction(ackWithInfo));
        assertNotNull(ackWithInfoDecoded);
        assertEquals(BulletinActionDecoder.Kind.ACKNOWLEDGE, ackWithInfoDecoded.kind());

        byte[] ackCorruptInfo = BridgeTestBytes.concat(ackNoInfo, BridgeTestBytes.hex("220568656c6c6f"));
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_ACKNOWLEDGE_ACTION, false, packAction(ackCorruptInfo)));

        // Type 6: BLTPBHandleSnoozeActionRequest (with and without valid actionInfo)
        byte[] snoozeBytes = new BulletinDistributorCodec.SnoozeActionRequest("PUB-6", "REC-6", "com.calendar")
                .encode(Map.of());
        var snoozeAction = BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false, packAction(snoozeBytes));
        assertNotNull(snoozeAction);
        assertEquals(BulletinActionDecoder.Kind.SNOOZE, snoozeAction.kind());
        assertEquals("PUB-6", snoozeAction.publisherId());
        assertEquals("REC-6", snoozeAction.recordId());
        assertEquals("com.calendar", snoozeAction.sectionId());

        byte[] snoozeNoInfo = new BulletinDistributorCodec.SnoozeActionRequest("PUB-6", "REC-6", "com.calendar").encode();
        byte[] snoozeCorruptInfo = BridgeTestBytes.concat(snoozeNoInfo, BridgeTestBytes.hex("22070a0568656c6c6f"));
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_SNOOZE_ACTION, false, packAction(snoozeCorruptInfo)));

        // Type 10: BLTPBRemoveBulletinRequest (Watch -> Phone uses type 10, NOT Phone -> Watch type 2!)
        byte[] removeBytes = new BulletinDistributorCodec.RemoveBulletinRequest("PUB-10", "REC-10", "com.chat").encode();
        assertNull(BulletinActionDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_BULLETIN, false, packAction(removeBytes)));
        var removeAction = BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, false, packAction(removeBytes));
        assertNotNull(removeAction);
        assertEquals(BulletinActionDecoder.Kind.REMOVE_BULLETIN, removeAction.kind());
        assertEquals("PUB-10", removeAction.publisherId());
        assertEquals("REC-10", removeAction.recordId());
        assertEquals("com.chat", removeAction.sectionId());
        assertNull(BulletinActionDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_BULLETIN_FROM_WATCH, true, packAction(removeBytes)));
    }

    // --- BulletinSettingsCodecAndDecoderTest ---

    @Test
    public void extendedSectionInfoFieldsRoundTripAndValidate() {
        var stripped = new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", false, null,
                true, Boolean.TRUE, BulletinDistributorCodec.GROUPING_BY_APP,
                1, 2, 1, 2);
        byte[] encoded = new BulletinDistributorCodec.SetSectionInfoRequest(stripped).encode();
        var decoded = BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(encoded).sectionInfo();

        assertEquals("com.chat.app", decoded.sectionId());
        assertEquals("Chat App", decoded.displayName());
        assertFalse(decoded.allowsNotifications());
        assertNull(decoded.icon());
        assertTrue(decoded.iconsStripped());
        assertEquals(Boolean.TRUE, decoded.phoneAllowsNotifications());
        assertEquals(Integer.valueOf(BulletinDistributorCodec.GROUPING_BY_APP), decoded.groupingSetting());
        assertEquals(Integer.valueOf(1), decoded.authorizationStatus());
        assertEquals(Integer.valueOf(2), decoded.phoneAuthorizationStatus());
        assertEquals(Integer.valueOf(1), decoded.lockScreenSetting());
        assertEquals(Integer.valueOf(2), decoded.notificationCenterSetting());

        // Contradictory iconsStripped=true with non-null icon is rejected.
        var icon = new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(19, new byte[]{1, 2, 3, 4}, false)));
        var badStripped = new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, icon,
                true, null, null, null, null, null, null);
        assertThrows(IllegalArgumentException.class, badStripped::encode);

        // Out-of-range settings fail closed.
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, 3, null, null, null, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, 5, null, null, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, null, null, 3, null).encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.SectionInfo(
                "com.chat.app", "Chat App", true, null, false, null, null, null, null, null, 3).encode());

        // Duplicate field 1 in SetSectionInfoRequest fails closed.
        byte[] dup = BridgeTestBytes.concat(encoded, encoded);
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoRequest.decodeExact(dup));
    }

    @Test
    public void setSectionInfoResponseRoundTripsAndRejectsCorruptWire() {
        byte[] empty = new BulletinDistributorCodec.SetSectionInfoResponse().encode();
        assertEquals(0, empty.length);
        assertNotNull(BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(empty));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(null));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(BridgeTestBytes.hex("00")));
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.SetSectionInfoResponse.decodeExact(BridgeTestBytes.hex("0aff")));

        var decoded = BulletinSettingsDecoder.decode(
                BulletinDistributorCodec.TYPE_SET_SECTION_INFO, true, packSettings(empty));
        assertNotNull(decoded);
        assertEquals(BulletinSettingsDecoder.Kind.SET_SECTION_INFO_RESPONSE, decoded.kind());
    }

    @Test
    public void removeSectionRequestRoundTripsAndFailsClosed() {
        var req = new BulletinDistributorCodec.RemoveSectionRequest("com.example.removed");
        byte[] encoded = req.encode();
        var decoded = BulletinDistributorCodec.RemoveSectionRequest.decodeExact(encoded);
        assertEquals("com.example.removed", decoded.sectionId());

        var event = BulletinSettingsDecoder.decode(
                BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, packSettings(encoded));
        assertNotNull(event);
        assertEquals(BulletinSettingsDecoder.Kind.REMOVE_SECTION, event.kind());
        assertEquals("com.example.removed", event.sectionId());

        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.RemoveSectionRequest(" ").encode());
        assertThrows(IllegalArgumentException.class, () -> new BulletinDistributorCodec.RemoveSectionRequest("a".repeat(257)).encode());
        assertThrows(IllegalArgumentException.class, () -> BulletinDistributorCodec.RemoveSectionRequest.decodeExact(new byte[0]));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, true, packSettings(encoded)));
    }

    @Test
    public void alertLevelGroupingSoundAndCriticalAlertRoundTripAndValidateRanges() {
        for (int level = 0; level <= 3; level++) {
            for (boolean mirror : new boolean[]{false, true}) {
                byte[] wire = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(level, "com.app", mirror).encode();
                var parsed = BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(wire);
                assertEquals(level, parsed.level());
                assertEquals("com.app", parsed.sectionId());
                assertEquals(mirror, parsed.mirror());

                var event = BulletinSettingsDecoder.decode(
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, false, packSettings(wire));
                assertNotNull(event);
                assertEquals(BulletinSettingsDecoder.Kind.SET_ALERT_LEVEL, event.kind());
                assertEquals("com.app", event.sectionId());
                assertEquals(Integer.valueOf(level), event.value());
                assertEquals(Boolean.valueOf(mirror), event.mirror());
            }
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(4, "com.app", true).encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(BridgeTestBytes.hex("08041207636f6d2e617070")));
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsAlertLevelRequest.decodeExact(BridgeTestBytes.hex("08011207636f6d2e6170701802")));

        for (int grouping = 0; grouping <= 2; grouping++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsGroupingRequest(grouping, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, false, packSettings(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_GROUPING, event.kind());
            assertEquals(Integer.valueOf(grouping), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsGroupingRequest(3, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsGroupingRequest.decodeExact(BridgeTestBytes.hex("08031207636f6d2e617070")));

        for (int sound = 0; sound <= 1; sound++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsSoundRequest(sound, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, false, packSettings(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_SOUND, event.kind());
            assertEquals(Integer.valueOf(sound), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsSoundRequest(2, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsSoundRequest.decodeExact(BridgeTestBytes.hex("08021207636f6d2e617070")));

        for (int critical = 0; critical <= 2; critical++) {
            byte[] wire = new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(critical, "com.app").encode();
            var event = BulletinSettingsDecoder.decode(
                    BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_CRITICAL_ALERT, false, packSettings(wire));
            assertNotNull(event);
            assertEquals(BulletinSettingsDecoder.Kind.SET_CRITICAL_ALERT, event.kind());
            assertEquals(Integer.valueOf(critical), event.value());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new BulletinDistributorCodec.SetNotificationsCriticalAlertRequest(3, "com.app").encode());
        assertThrows(IllegalArgumentException.class, () ->
                BulletinDistributorCodec.SetNotificationsCriticalAlertRequest.decodeExact(BridgeTestBytes.hex("08031207636f6d2e617070")));
    }

    @Test
    public void settingsDecoderRejectsMissingTrailerUnsupportedTypesAndPreservesCallerBuffer() {
        byte[] core = new BulletinDistributorCodec.RemoveSectionRequest("com.app").encode();
        assertThrows(IllegalArgumentException.class, () ->
                BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, core));

        byte[] packed = packSettings(core);
        byte[] copy = packed.clone();
        assertNotNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, packed));
        assertArrayEquals(copy, packed);

        packed[packed.length - 1] = 0x7f;
        assertThrows(IllegalArgumentException.class, () ->
                BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_REMOVE_SECTION, false, packed));

        // Sequence ACK (12) and unsupported types return null.
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_ACK_INITIAL_SEQUENCE, false, packSettings(new byte[0])));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_SET_SECTION_SUBTYPE_ICON, false, packSettings(core)));
        assertNull(BulletinSettingsDecoder.decode(BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, true, packSettings(core)));
    }
}
