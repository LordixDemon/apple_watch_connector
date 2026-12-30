package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

/**
 * Pure-JVM regression suite for Phase 3 notification extraction, quick reply, rich messaging,
 * image/avatar handling, retry scheduling, group summaries, and lifecycle edge cases.
 */
public final class NotificationExtractionAndLifecycleTest {

    // --- Bug #2 & #22: uniqueReplyTarget tier priority, WearableExtender dedup, auth exclusion ---

    @Test
    public void replyTargetPrefersPrimaryOverDuplicateWearableExtenderAndRejectsAuthRequired() {
        Object primaryIntent = new Object();
        Object wearableIntent = new Object();

        // WhatsApp/Telegram/Signal/Google Messages pattern: distinct PendingIntents for standard vs wearable reply.
        var candidates = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "primary-reply", false, true, false, "reply_key", "Reply", primaryIntent),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "wearable-reply", true, true, false, "reply_key", "Reply", wearableIntent));
        assertEquals("Primary semantic reply must win instead of returning null",
                "primary-reply", NotificationRelayHelpers.selectUniqueReplyCandidate(candidates));

        // When primary reply requires authentication, fall back cleanly to non-auth wearable semantic reply (Bug #22).
        var primaryAuthRequired = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "primary-auth", false, true, true, "reply_key", "Reply", primaryIntent),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "wearable-ok", true, true, false, "reply_key", "Reply", wearableIntent));
        assertEquals("wearable-ok", NotificationRelayHelpers.selectUniqueReplyCandidate(primaryAuthRequired));

        // Only auth-required reply actions -> fail closed (null).
        var onlyAuth = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "auth-only", false, true, true, "reply_key", "Reply", primaryIntent));
        assertNull(NotificationRelayHelpers.selectUniqueReplyCandidate(onlyAuth));

        // Wearable semantic (Tier 2) beats primary non-semantic free-form (Tier 3).
        var tier2BeatsTier3 = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "primary-generic", false, false, false, "generic", "Answer", primaryIntent),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "wearable-semantic", true, true, false, "reply_key", "Reply", wearableIntent));
        assertEquals("wearable-semantic", NotificationRelayHelpers.selectUniqueReplyCandidate(tier2BeatsTier3));

        // Primary non-semantic free-form (Tier 3) beats wearable non-semantic free-form (Tier 4).
        var tier3BeatsTier4 = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "primary-freeform", false, false, false, "k1", "Reply", primaryIntent),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "wearable-freeform", true, false, false, "k2", "Reply", wearableIntent));
        assertEquals("primary-freeform", NotificationRelayHelpers.selectUniqueReplyCandidate(tier3BeatsTier4));

        // Wearable-only non-semantic free-form (Tier 4) works when higher tiers are absent.
        var tier4Only = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "wearable-only", true, false, false, "k2", "Reply", wearableIntent));
        assertEquals("wearable-only", NotificationRelayHelpers.selectUniqueReplyCandidate(tier4Only));

        // Duplicate entries within the same tier with identical resultKey + title collapse cleanly.
        var sameTierDup = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "first", false, true, false, "reply_key", " Reply ", new Object()),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "second", false, true, false, "reply_key", "reply", new Object()));
        assertEquals("first", NotificationRelayHelpers.selectUniqueReplyCandidate(sameTierDup));

        // Two genuinely distinct reply actions in the SAME tier fail closed (null).
        var ambiguous = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "reply-alice", false, true, false, "alice_key", "Reply to Alice", new Object()),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "reply-group", false, true, false, "group_key", "Reply to Group", new Object()));
        assertNull(NotificationRelayHelpers.selectUniqueReplyCandidate(ambiguous));

        // Single PendingIntent with two distinct free-form RemoteInput resultKeys is ambiguous -> fail closed.
        Object sharedIntent = new Object();
        var multiInput = List.of(
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "subject", false, true, false, "subject_key", "Reply", sharedIntent),
                new NotificationRelayHelpers.ReplyCandidate<>(
                        "body", false, true, false, "body_key", "Reply", sharedIntent));
        assertNull(NotificationRelayHelpers.selectUniqueReplyCandidate(multiInput));
    }

    // --- Bug #3: MessagingStyle identical consecutive messages & stickers + reconcile stability ---

    @Test
    public void messagingStyleFingerprintDistinguishesConsecutiveIdenticalMessagesAndRemainsStableOnReconcile() {
        var msg1 = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_001_000L, "Alice", "tel:+15551234", "alice",
                null, null, "Alice", false, 1);
        var msg2 = new NotificationRelayHelpers.MessagingSummary(
                true, 2, 1_700_000_005_000L, "Alice", "tel:+15551234", "alice",
                null, null, "Alice", false, 1);
        var fpInput1 = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "ok", "WhatsApp", true, List.of("Mark read"), 0, 1_700_000_001_000L, msg1);
        var fpInput2 = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "ok", "WhatsApp", true, List.of("Mark read"), 0, 1_700_000_005_000L, msg2);

        byte[] hash1 = NotificationRelayHelpers.computeFingerprint(fpInput1, null);
        byte[] hash1Reconcile = NotificationRelayHelpers.computeFingerprint(fpInput1, null);
        byte[] hash2 = NotificationRelayHelpers.computeFingerprint(fpInput2, null);

        assertArrayEquals("Unchanged SBN must produce identical fingerprint on reconcileSnapshot",
                hash1, hash1Reconcile);
        assertFalse("Second consecutive 'ok' must produce a distinct fingerprint",
                Arrays.equals(hash1, hash2));

        // Two consecutive voice notes with identical placeholder text & same postTime but distinct data URIs.
        var voice1 = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_010_000L, "Bob", null, "bob",
                "audio/ogg", "content://chat/voice/1", null, false, 1);
        var voice2 = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_010_000L, "Bob", null, "bob",
                "audio/ogg", "content://chat/voice/2", null, false, 1);
        byte[] voiceHash1 = NotificationRelayHelpers.computeFingerprint(
                new NotificationRelayHelpers.FingerprintInput(
                        "Bob", null, "Audio", "Telegram", true, List.of(), 0, 1_700_000_010_000L, voice1),
                null);
        byte[] voiceHash2 = NotificationRelayHelpers.computeFingerprint(
                new NotificationRelayHelpers.FingerprintInput(
                        "Bob", null, "Audio", "Telegram", true, List.of(), 0, 1_700_000_010_000L, voice2),
                null);
        assertFalse("Consecutive voice notes with different URIs must produce distinct fingerprints",
                Arrays.equals(voiceHash1, voiceHash2));

        // Base fingerprint stays identical regardless of whether image bytes are included (Bug #16).
        byte[] base1 = NotificationRelayHelpers.computeBaseFingerprint(fpInput1);
        byte[] base1Again = NotificationRelayHelpers.computeBaseFingerprint(fpInput1);
        assertArrayEquals(base1, base1Again);
        byte[] withImage = NotificationRelayHelpers.computeFingerprint(fpInput1, new byte[]{1, 2, 3, 4});
        assertFalse(Arrays.equals(hash1, withImage));

        // postTime-independent media base fingerprint ignores notify() timestamp bumps but still
        // distinguishes content/actions/messaging changes.
        var bumpedPostTime = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "ok", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_009_000L, msg1);
        assertArrayEquals(NotificationRelayHelpers.computeMediaBaseFingerprint(fpInput1),
                NotificationRelayHelpers.computeMediaBaseFingerprint(bumpedPostTime));
        byte[] mediaBase = NotificationRelayHelpers.computeMediaBaseFingerprint(fpInput1);
        assertFalse(Arrays.equals(NotificationRelayHelpers.computeBaseFingerprint(fpInput1),
                NotificationRelayHelpers.computeBaseFingerprint(bumpedPostTime)));
        var changedActions = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "ok", "WhatsApp", true, List.of("Archive"), 0,
                1_700_000_001_000L, msg1);
        assertFalse(Arrays.equals(mediaBase,
                NotificationRelayHelpers.computeMediaBaseFingerprint(changedActions)));

        // Content hash distinguishes same-length/different-dimension image byte payloads.
        long hashA = NotificationRelayHelpers.imageContentHash(new byte[]{1, 2, 3, 4, 5});
        long hashB = NotificationRelayHelpers.imageContentHash(new byte[]{1, 2, 3, 4, 6});
        assertEquals(hashA, NotificationRelayHelpers.imageContentHash(new byte[]{1, 2, 3, 4, 5}));
        assertFalse(hashA == hashB);

        // Same descriptor / same-size TYPE_BITMAP/TYPE_DATA update still qualifies as media-only
        // when the extracted image content hash changed.
        assertTrue(NotificationRelayHelpers.isMediaOnlyUpdate(
                true, true, "large-icon:Icon(typ=BITMAP size=400x300)",
                "large-icon:Icon(typ=BITMAP size=400x300)", 11L, 22L));
        assertFalse(NotificationRelayHelpers.isMediaOnlyUpdate(
                true, true, "large-icon:Icon(typ=BITMAP size=400x300)",
                "large-icon:Icon(typ=BITMAP size=400x300)", 11L, 11L));
        assertTrue(NotificationRelayHelpers.isMediaOnlyUpdate(
                true, true, "msg-uri:content://a", "msg-uri:content://b", 11L, 11L));
        assertFalse(NotificationRelayHelpers.isMediaOnlyUpdate(
                false, true, "msg-uri:content://a", "msg-uri:content://b", 11L, 22L));
        assertFalse(NotificationRelayHelpers.isMediaOnlyUpdate(
                true, false, null, "pic-bmp:1x1:ab", null, 22L));
    }

    // --- Bug #4 & #21: Latest-message-only image URI + alpha compositing + MediaCache + generations ---

    @Test
    public void latestMessagingImageNeverFallsBackToStaleOlderPhoto() {
        var olderPhoto = new NotificationRelayHelpers.MessageMediaCandidate(
                "image/png", "content://chat.provider/img/1");
        var newerPhoto = new NotificationRelayHelpers.MessageMediaCandidate(
                "IMAGE/WEBP", "content://chat.provider/img/2");
        var plainText = new NotificationRelayHelpers.MessageMediaCandidate(null, null);
        var videoMsg = new NotificationRelayHelpers.MessageMediaCandidate(
                "video/mp4", "content://chat.provider/vid/3");
        var remoteImg = new NotificationRelayHelpers.MessageMediaCandidate(
                "image/jpeg", "https://example.invalid/remote.jpg");

        assertEquals("content://chat.provider/img/2",
                NotificationRelayHelpers.selectLatestMessagingImageUri(List.of(olderPhoto, newerPhoto)));
        assertNull("New text after older photo MUST NOT re-attach older photo",
                NotificationRelayHelpers.selectLatestMessagingImageUri(List.of(olderPhoto, plainText)));
        assertNull("New video after older photo MUST NOT fall back to older photo",
                NotificationRelayHelpers.selectLatestMessagingImageUri(List.of(olderPhoto, videoMsg)));
        assertNull("Remote HTTP URI MUST be ignored without falling back to older photo",
                NotificationRelayHelpers.selectLatestMessagingImageUri(List.of(olderPhoto, remoteImg)));
        assertNull(NotificationRelayHelpers.selectLatestMessagingImageUri(List.of()));
    }

    @Test
    public void largeIconFallbackRequiresPhotoLikeDimensionsAndBoundedDiagnosticCodes() {
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(8, 8));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(48, 48));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(96, 96));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(192, 192));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(256, 256));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(324, 324));
        assertFalse(NotificationRelayHelpers.isUsableLargeIconDimensions(432, 432));
        assertTrue(NotificationRelayHelpers.isUsableLargeIconDimensions(107, 80));
        assertTrue(NotificationRelayHelpers.isUsableLargeIconDimensions(160, 120));

        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4};
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 1, 2, 3, 4};
        assertEquals("pic_bmp_png_1k", NotificationRelayHelpers.imageAttachedCode(
                NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP, png));
        assertEquals("msg_uri_jpeg_1k", NotificationRelayHelpers.imageAttachedCode(
                NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI, jpeg));
        assertEquals("large_icon_too_small", NotificationRelayHelpers.imageDroppedCode(
                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                NotificationRelayHelpers.ImageDropReason.TOO_SMALL));
        assertEquals("pic_icon_failed", NotificationRelayHelpers.imageDroppedCode(
                NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                NotificationRelayHelpers.ImageDropReason.FAILED));
        for (NotificationRelayHelpers.ImageDropReason reason
                : NotificationRelayHelpers.ImageDropReason.values()) {
            String code = NotificationRelayHelpers.imageDroppedCode(
                    NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON, reason);
            assertTrue(code.length() <= NotificationDeliveryDiagnostics.MAX_DETAIL_CODE_LENGTH);
            assertEquals(code, NotificationDeliveryDiagnostics.sanitizeDetailCode(code));
            assertFalse(code.toLowerCase(java.util.Locale.ROOT).contains("alice"));
            assertFalse(code.contains("@"));
        }

        assertEquals(NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP,
                NotificationRelayHelpers.imageSourceKind("pic-bmp:400x300:abc"));
        assertEquals(NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                NotificationRelayHelpers.imageSourceKind("pic-icon:uri:content://media/1"));
        assertEquals(NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                NotificationRelayHelpers.imageSourceKind("msg-uri:content://chat/1"));
        assertEquals(NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                NotificationRelayHelpers.imageSourceKind("large-icon:bmp:400x300:abc"));
        assertEquals(NotificationRelayHelpers.ImageSourceKind.NONE,
                NotificationRelayHelpers.imageSourceKind(null));
    }

    @Test
    public void imageOnlyUpdateOfDeliveredBulletinStaysQuietModify() {
        var defaults = NotificationRelaySettings.AppWatchPreferences.DEFAULT;
        var normal = NotificationRelayHelpers.resolveAlerting(
                false, false, false, defaults, false, false, false);
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_ADD, normal.updateType());

        var quiet = NotificationRelayHelpers.resolveImageUpdateAlerting(true, true, normal);
        assertFalse(quiet.shouldPlayLightsAndSirens());
        assertFalse(quiet.includesSound());
        assertFalse(quiet.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE, quiet.interruptionLevel());
        assertFalse(quiet.suppressDelayForForwardedBulletins());
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_MODIFY, quiet.updateType());

        var beforeDelivery = NotificationRelayHelpers.resolveImageUpdateAlerting(true, false, normal);
        assertEquals(normal, beforeDelivery);
    }

    @Test
    public void alphaCompositingUsesDarkNeutralWatchSurfaceInsteadOfBlack() {
        int surface = NotificationRelayHelpers.WATCH_CARD_SURFACE_COLOR; // 0xFF1C1C1E
        assertEquals(0xFF1C1C1E, surface);

        // Fully transparent pixel -> watchOS card surface #1C1C1E, never #000000.
        assertEquals(0xFF1C1C1E, NotificationRelayHelpers.compositePixelOverSurface(0x00000000, surface));
        assertEquals(0xFF1C1C1E, NotificationRelayHelpers.compositePixelOverSurface(0x00FFFFFF, surface));

        // Fully opaque pixel -> unchanged.
        assertEquals(0xFFE53935, NotificationRelayHelpers.compositePixelOverSurface(0xFFE53935, surface));

        // 50% alpha white over #1C1C1E blends smoothly (~0x8E, 0x8E, 0x8F) with opaque alpha 0xFF.
        int blended = NotificationRelayHelpers.compositePixelOverSurface(0x80FFFFFF, surface);
        assertEquals(0xFF, (blended >>> 24) & 0xFF);
        int r = (blended >>> 16) & 0xFF;
        int g = (blended >>> 8) & 0xFF;
        int b = blended & 0xFF;
        assertTrue("Expected blended red near 142, got " + r, Math.abs(r - 142) <= 2);
        assertTrue("Expected blended green near 142, got " + g, Math.abs(g - 142) <= 2);
        assertTrue("Expected blended blue near 143, got " + b, Math.abs(b - 143) <= 2);
    }

    @Test
    public void mediaCacheAndGenerationGuardPreventStaleAsyncOverwrite() {
        var cache = new NotificationRelayHelpers.MediaCache(2, 16);
        var k1 = new NotificationRelayHelpers.MediaCacheKey("k1", 100L, "msg-uri:1");
        var k2 = new NotificationRelayHelpers.MediaCacheKey("k2", 100L, "msg-uri:2");
        var k3 = new NotificationRelayHelpers.MediaCacheKey("k3", 100L, "msg-uri:3");

        assertFalse(cache.get(k1).hit());

        // Caches null/absent result distinctly from MISS so revoked URIs are not retried in a loop.
        cache.put(k1, null);
        var emptyHit = cache.get(k1);
        assertTrue(emptyHit.hit());
        assertNull(emptyHit.bytes());

        // Defensively copies returned bytes and evicts LRU entries at entry/byte cap.
        cache.put(k2, new byte[]{1, 2, 3, 4, 5, 6, 7, 8});
        var hit2 = cache.get(k2);
        assertTrue(hit2.hit());
        hit2.bytes()[0] = 99;
        assertEquals(1, cache.get(k2).bytes()[0]);

        cache.put(k3, new byte[]{10, 11, 12, 13, 14, 15, 16, 17, 18, 19}); // total > 16 -> evicts LRU k1 then k2
        assertTrue(cache.get(k3).hit());
        assertTrue(cache.totalBytes() <= 16);
        assertTrue(cache.size() <= 2);

        cache.clear();
        assertEquals(0, cache.size());
        assertEquals(0, cache.totalBytes());

        // Latest-wins generation guard rejects stale completions after newer post, remove, or unpair.
        var gens = new NotificationRelayHelpers.KeyGenerationTracker(4);
        long g1 = gens.nextGeneration("chat-1");
        assertTrue(gens.isCurrent("chat-1", g1));

        long g2 = gens.nextGeneration("chat-1");
        assertFalse("Older generation must be rejected after newer post", gens.isCurrent("chat-1", g1));
        assertTrue(gens.isCurrent("chat-1", g2));

        gens.invalidate("chat-1");
        assertFalse("Removed notification must reject in-flight media completion", gens.isCurrent("chat-1", g2));

        long g3 = gens.nextGeneration("chat-2");
        gens.invalidateAll();
        assertFalse("Unpair/disconnect must invalidate all in-flight generations", gens.isCurrent("chat-2", g3));
    }

    // --- Rich Metadata: threadId, CommunicationContext, Alerting & Bug #7 (undelivered ADD) ---

    @Test
    public void threadIdAndCommunicationContextPopulateVerifiedFieldsCleanly() {
        assertEquals("sc-42",
                NotificationRelayHelpers.resolveThreadId("sc-42", "grp", "com.whatsapp", "0|key"));
        assertEquals("com.whatsapp:grp",
                NotificationRelayHelpers.resolveThreadId("  ", "grp", "com.whatsapp", "0|key"));
        assertEquals("0|key",
                NotificationRelayHelpers.resolveThreadId(null, null, "com.whatsapp", "0|key"));

        var messaging = new NotificationRelayHelpers.MessagingSummary(
                true, 3, 1_700_000_000_000L, "Alice", "tel:+15551234567", "alice-id",
                null, null, "Family Chat", true, 4);
        var ctx = NotificationRelayHelpers.buildCommunicationContext(
                "com.whatsapp", "WhatsApp", "sc-42", messaging);
        assertNotNull(ctx);
        assertEquals("sc-42", ctx.identifier());
        assertEquals("com.whatsapp", ctx.bundleIdentifier());
        assertEquals("Family Chat", ctx.displayName());
        assertEquals(Boolean.FALSE, ctx.replyToCurrentUser());
        assertEquals(Integer.valueOf(4), ctx.recipientCount());
        assertNotNull(ctx.sender());
        assertEquals("+15551234567", ctx.sender().handle());
        assertEquals(2, ctx.sender().handleType());
        assertEquals("WhatsApp", ctx.sender().serviceName());
        assertEquals("Alice", ctx.sender().displayName());
        assertEquals("alice-id", ctx.sender().customIdentifier());

        var emailMsg = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1000L, "Bob", "mailto:bob@example.com", null, null, null, null, false, 1);
        var emailCtx = NotificationRelayHelpers.buildCommunicationContext(
                "com.mail", "Mail", "thread-1", emailMsg);
        assertNotNull(emailCtx);
        assertEquals("bob@example.com", emailCtx.sender().handle());
        assertEquals(1, emailCtx.sender().handleType());
        assertEquals(Integer.valueOf(1), emailCtx.recipientCount());

        assertNull(NotificationRelayHelpers.buildCommunicationContext(
                "com.whatsapp", "WhatsApp", "sc-42", NotificationRelayHelpers.MessagingSummary.NONE));
    }

    @Test
    public void undeliveredOnlyAlertOnceKeepsAddAndAlertsWhileQuietAndSoundPrefsAreHonored() {
        var defaultPrefs = NotificationRelaySettings.AppWatchPreferences.DEFAULT;
        var quietPrefs = new NotificationRelaySettings.AppWatchPreferences(
                BulletinDistributorCodec.ALERT_LEVEL_NOTIFICATION_CENTER,
                BulletinDistributorCodec.GROUPING_DEFAULT,
                true);
        var muteSoundPrefs = new NotificationRelaySettings.AppWatchPreferences(
                BulletinDistributorCodec.ALERT_LEVEL_ALL,
                BulletinDistributorCodec.GROUPING_DEFAULT,
                false);

        // Bug #7: undelivered notification with FLAG_ONLY_ALERT_ONCE keeps UPDATE_TYPE_ADD + alerting!
        var undelivered = NotificationRelayHelpers.resolveAlerting(
                false, false, false, defaultPrefs, true, false, false);
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_ADD, undelivered.updateType());
        assertTrue(undelivered.shouldPlayLightsAndSirens());
        assertTrue(undelivered.includesSound());
        assertTrue(undelivered.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_ACTIVE, undelivered.interruptionLevel());
        assertTrue(undelivered.suppressDelayForForwardedBulletins());

        // Once deliveredToWatch == true, FLAG_ONLY_ALERT_ONCE mutes and uses UPDATE_TYPE_MODIFY.
        var deliveredOnce = NotificationRelayHelpers.resolveAlerting(
                false, false, false, defaultPrefs, true, true, false);
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_MODIFY, deliveredOnce.updateType());
        assertFalse(deliveredOnce.shouldPlayLightsAndSirens());
        assertFalse(deliveredOnce.includesSound());
        assertFalse(deliveredOnce.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE, deliveredOnce.interruptionLevel());
        assertFalse(deliveredOnce.suppressDelayForForwardedBulletins());

        // Per-app ALERT_LEVEL_NOTIFICATION_CENTER forces passive quiet delivery.
        var appQuiet = NotificationRelayHelpers.resolveAlerting(
                false, false, false, quietPrefs, false, false, true);
        assertFalse(appQuiet.shouldPlayLightsAndSirens());
        assertFalse(appQuiet.includesSound());
        assertFalse(appQuiet.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE, appQuiet.interruptionLevel());
        assertFalse(appQuiet.suppressDelayForForwardedBulletins());

        // Per-app soundEnabled=false keeps lights/display/ACTIVE, disables includesSound only.
        var soundOff = NotificationRelayHelpers.resolveAlerting(
                false, false, false, muteSoundPrefs, false, false, false);
        assertTrue(soundOff.shouldPlayLightsAndSirens());
        assertFalse(soundOff.includesSound());
        assertTrue(soundOff.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_ACTIVE, soundOff.interruptionLevel());
        assertTrue(soundOff.suppressDelayForForwardedBulletins());

        // ScreenOnMode.DELIVER_QUIETLY while unlocked -> PASSIVE quiet delivery.
        var unlockedQuiet = NotificationRelayHelpers.resolveAlerting(
                false, false, true, defaultPrefs, false, false, false);
        assertFalse(unlockedQuiet.shouldPlayLightsAndSirens());
        assertFalse(unlockedQuiet.includesSound());
        assertFalse(unlockedQuiet.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE, unlockedQuiet.interruptionLevel());

        // Alarm/Call/high-priority full-screen -> TIME_SENSITIVE (2) + suppressDelay=true.
        assertTrue(NotificationRelayHelpers.isTimeSensitiveSource("alarm", false, 3));
        assertTrue(NotificationRelayHelpers.isTimeSensitiveSource("call", false, 3));
        assertTrue(NotificationRelayHelpers.isTimeSensitiveSource("msg", true, 4));
        assertFalse(NotificationRelayHelpers.isTimeSensitiveSource("msg", true, 3));
        var timeSensitive = NotificationRelayHelpers.resolveAlerting(
                false, false, false, defaultPrefs, false, false, true);
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE, timeSensitive.interruptionLevel());
        assertTrue(timeSensitive.suppressDelayForForwardedBulletins());
    }

    // --- Bug #11 & #15: ScreenOnMode SKIP suppression + ineligible transitions trigger removal ---

    @Test
    public void screenOnSuppressedTrackerPreventsFloodOnReconcileAndPrunesOnRemoval() {
        var tracker = new NotificationRelayHelpers.ScreenOnSuppressedTracker(3);
        byte[] fp1 = new byte[32]; fp1[0] = 1;
        byte[] fp2 = new byte[32]; fp2[0] = 2;
        byte[] fp3 = new byte[32]; fp3[0] = 3;
        byte[] fp4 = new byte[32]; fp4[0] = 4;

        tracker.record("k1", fp1);
        assertTrue(tracker.isSuppressed("k1", fp1));
        assertFalse("Updated content fingerprint must not stay suppressed", tracker.isSuppressed("k1", fp2));

        // Bounded LRU eviction.
        tracker.record("k2", fp2);
        tracker.record("k3", fp3);
        tracker.record("k4", fp4);
        assertEquals(3, tracker.size());
        assertFalse("LRU entry k1 evicted", tracker.isSuppressed("k1", fp1));
        assertTrue(tracker.isSuppressed("k4", fp4));

        // Retain only still-active keys during reconcileSnapshot.
        tracker.retainKeys(Set.of("k2", "k4"));
        assertTrue(tracker.isSuppressed("k2", fp2));
        assertFalse(tracker.isSuppressed("k3", fp3));
        assertTrue(tracker.isSuppressed("k4", fp4));

        tracker.clear();
        assertEquals(0, tracker.size());
    }

    @Test
    public void ineligibleTransitionsRemoveActiveMirroredCardWhileSkipRetainsActiveCard() {
        var policyAlways = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true);
        var policySkip = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.SKIP, true);
        var policyBlocked = new NotificationRelayPolicy(
                true, Set.of("com.chat"), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true);

        var normal = new NotificationRelayHelpers.EligibilityInput(
                "com.chat", "dev.applewatchandroid.bridge", false,
                false, false, false, false, false,
                "msg", 0, false, false, false, false);
        assertEquals(NotificationRelayHelpers.PostAction.FORWARD,
                NotificationRelayHelpers.evaluatePostTransition(normal, policyAlways, true, true));
        assertEquals(NotificationRelayHelpers.PostAction.SKIP_SCREEN_ON,
                NotificationRelayHelpers.evaluatePostTransition(normal, policySkip, true, true));
        assertEquals(NotificationRelayHelpers.PostAction.FORWARD,
                NotificationRelayHelpers.evaluatePostTransition(normal, policySkip, false, true));

        // Every ineligible transition on an active card MUST return REMOVE_ACTIVE (Bug #15)!
        List<NotificationRelayHelpers.EligibilityInput> ineligibleCases = List.of(
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        true, false, false, false, false, "msg", 0, false, false, false, false), // ongoing
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, true, false, false, false, "msg", 0, false, false, false, false), // foreground service
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, false, false, true, "msg", 0, false, false, false, false), // FLAG_LOCAL_ONLY
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, false, false, false, "msg", 100, false, false, false, false), // progress bar
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, false, false, false, "progress", 0, false, false, false, false), // CATEGORY_PROGRESS
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, false, false, false, "msg", 0, false, false, true, false), // IMPORTANCE_MIN
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, false, false, false, "msg", 0, false, true, false, false), // suspended/ambient
                new NotificationRelayHelpers.EligibilityInput(
                        "com.chat", "dev.applewatchandroid.bridge", false,
                        false, false, true, true, false, "msg", 0, false, false, false, false) // summary w/ child
        );
        for (var ineligible : ineligibleCases) {
            assertEquals(NotificationRelayHelpers.PostAction.REMOVE_ACTIVE,
                    NotificationRelayHelpers.evaluatePostTransition(ineligible, policyAlways, true, true));
            assertEquals(NotificationRelayHelpers.PostAction.REMOVE_ACTIVE,
                    NotificationRelayHelpers.evaluatePostTransition(ineligible, policySkip, true, true));
            assertEquals(NotificationRelayHelpers.PostAction.IGNORE,
                    NotificationRelayHelpers.evaluatePostTransition(ineligible, policyAlways, true, false));
        }

        // Blocked app also triggers REMOVE_ACTIVE when active.
        assertEquals(NotificationRelayHelpers.PostAction.REMOVE_ACTIVE,
                NotificationRelayHelpers.evaluatePostTransition(normal, policyBlocked, false, true));
    }

    // --- Bug #17: Childless FLAG_GROUP_SUMMARY allowed, summary with children dropped ---

    @Test
    public void groupSummaryIsAllowedWhenChildlessAndSuppressedOnlyWhenSiblingChildExists() {
        var tracker = new NotificationRelayHelpers.GroupChildTracker();
        tracker.record("sum-1", "com.mail", "inbox", true);
        assertFalse("Childless summary must NOT report a non-summary child",
                tracker.hasNonSummaryChild("com.mail", "inbox", "sum-1"));

        // Different package or different groupKey must NOT suppress com.mail/inbox summary.
        tracker.record("other-pkg-child", "com.chat", "inbox", false);
        tracker.record("other-grp-child", "com.mail", "promo", false);
        assertFalse(tracker.hasNonSummaryChild("com.mail", "inbox", "sum-1"));

        var childlessSummary = new NotificationRelayHelpers.EligibilityInput(
                "com.mail", "dev.applewatchandroid.bridge", false,
                false, false, true, false, false, "email", 0, false, false, false, false);
        assertTrue(NotificationRelayHelpers.isEligibleSource(childlessSummary));

        // Adding a non-summary child in the SAME (packageName, groupKey) suppresses the summary.
        tracker.record("child-1", "com.mail", "inbox", false);
        assertTrue(tracker.hasNonSummaryChild("com.mail", "inbox", "sum-1"));
        assertEquals(List.of("sum-1"), tracker.activeSummariesForGroup("com.mail", "inbox"));

        var summaryWithChild = new NotificationRelayHelpers.EligibilityInput(
                "com.mail", "dev.applewatchandroid.bridge", false,
                false, false, true, true, false, "email", 0, false, false, false, false);
        assertFalse(NotificationRelayHelpers.isEligibleSource(summaryWithChild));

        // Removing the child restores childless state.
        tracker.remove("child-1");
        assertFalse(tracker.hasNonSummaryChild("com.mail", "inbox", "sum-1"));
    }

    // --- Bug #18: Watch-initiated dismiss echo suppression TTL map ---

    @Test
    public void watchDismissEchoSuppressorMatchesExactPublisherWithinTtlAndRespectsBounds() {
        var suppressor = new NotificationRelayHelpers.WatchDismissEchoSuppressor(10_000L, 3);
        suppressor.record("k1", "PUB-1", 1_000L);

        // Wrong publisherId (re-posted new notification on same androidKey) is NOT suppressed!
        assertFalse(suppressor.isSuppressed("k1", "PUB-NEW", 2_000L));
        assertFalse(suppressor.consumeIfSuppressed("k1", "PUB-NEW", 2_000L));

        // Exact publisherId within 10s TTL is suppressed and consumed once.
        assertTrue(suppressor.consumeIfSuppressed("k1", "PUB-1", 11_000L));
        assertFalse("Second removal after consumption must not be suppressed",
                suppressor.consumeIfSuppressed("k1", "PUB-1", 11_001L));

        // TTL expiry (> 10s) expires automatically.
        suppressor.record("k2", "PUB-2", 5_000L);
        assertFalse(suppressor.consumeIfSuppressed("k2", "PUB-2", 15_001L));

        // Bounded max entries (3) evicts eldest.
        suppressor.record("a", "PA", 20_000L);
        suppressor.record("b", "PB", 20_001L);
        suppressor.record("c", "PC", 20_002L);
        suppressor.record("d", "PD", 20_003L);
        assertEquals(3, suppressor.size());
        assertFalse(suppressor.isSuppressed("a", "PA", 20_004L));
        assertTrue(suppressor.isSuppressed("d", "PD", 20_004L));
    }

    // --- Bug #13: Retry backoff alignment (MAX_ATTEMPTS = 4) & earliest-wakeup non-clobbering ---

    @Test
    public void retrySchedulerAlignsAtMaxAttempts4AndNeverClobbersEarlierRetryTimer() {
        var scheduler = new NotificationRelayHelpers.RetryScheduler();
        UUID revA = UUID.randomUUID();
        UUID revB = UUID.randomUUID();

        // Attempt 1 -> 2s, Attempt 2 -> 5s, Attempt 3 -> 15s, Attempt 4 -> exhausted (NO useless 30s timer!).
        assertEquals(1, scheduler.recordFailure(revA, 1_000L));
        assertFalse(scheduler.isExhausted(revA));
        assertEquals(2_000L, scheduler.remainingDelayMs(revA, 1_000L));

        assertEquals(2, scheduler.recordFailure(revA, 3_000L));
        assertEquals(5_000L, scheduler.remainingDelayMs(revA, 3_000L));

        assertEquals(3, scheduler.recordFailure(revA, 8_000L));
        assertEquals(15_000L, scheduler.remainingDelayMs(revA, 8_000L));

        // revB fails once (2s retry) while revA is waiting 15s -> earliestWakeupMs MUST return 2s, NOT 15s!
        assertEquals(1, scheduler.recordFailure(revB, 8_000L));
        assertEquals(2_000L, scheduler.earliestWakeupMs(List.of(revA, revB), Set.of(), 8_000L));

        // If revB is in-flight, earliestWakeupMs returns revA's 15s delay.
        assertEquals(15_000L, scheduler.earliestWakeupMs(List.of(revA, revB), Set.of(revB), 8_000L));

        // 4th failure on revA marks exhausted with Long.MAX_VALUE (no 30s timer scheduled!).
        assertEquals(4, scheduler.recordFailure(revA, 23_000L));
        assertTrue(scheduler.isExhausted(revA));
        assertEquals(Long.MAX_VALUE, scheduler.remainingDelayMs(revA, 23_000L));
        assertEquals(Long.MAX_VALUE, scheduler.earliestWakeupMs(List.of(revA), Set.of(), 23_000L));

        // Pruning retired revisions cleans up cleanly.
        scheduler.retainAll(Set.of(revB));
        assertEquals(0, scheduler.attempts(revA));
        assertEquals(1, scheduler.attempts(revB));
    }

    @Test
    public void retrySchedulerNeverBusySpinsAtOneMsForCapacityBlockedOrSectionHeldDueRetries() {
        var scheduler = new NotificationRelayHelpers.RetryScheduler();
        UUID capacityBlockedRev = UUID.randomUUID();
        UUID heldRev = UUID.randomUUID();
        UUID futureRev = UUID.randomUUID();

        // Fail both capacityBlockedRev and heldRev at t=1_000ms -> due at t=3_000ms (2s backoff).
        assertEquals(1, scheduler.recordFailure(capacityBlockedRev, 1_000L));
        assertEquals(1, scheduler.recordFailure(heldRev, 1_000L));

        // (a) Capacity-full due retry (nextAttemptMs == 3_000 <= nowMs == 3_000 / 5_000) MUST return Long.MAX_VALUE, never 1L.
        assertEquals(Long.MAX_VALUE,
                scheduler.earliestWakeupMs(List.of(capacityBlockedRev), Set.of(), 3_000L));
        assertEquals(Long.MAX_VALUE,
                scheduler.earliestWakeupMs(List.of(capacityBlockedRev), Set.of(), 5_000L));

        // (b) SectionInfo-held due retry (rev in heldRevisions/excludedRevisions) MUST return Long.MAX_VALUE, never 1L.
        assertEquals(Long.MAX_VALUE,
                scheduler.earliestWakeupMs(List.of(heldRev), Set.of(heldRev), 3_000L));
        assertEquals(Long.MAX_VALUE,
                scheduler.earliestWakeupMs(List.of(heldRev), Set.of(heldRev), 5_000L));
        // Even before deadline, an excluded held revision must not drive wakeup.
        assertEquals(Long.MAX_VALUE,
                scheduler.earliestWakeupMs(List.of(heldRev), Set.of(heldRev), 2_000L));

        // When a future retry coexists with capacity-blocked & held due retries, return ONLY the future delay (never 1L).
        assertEquals(1, scheduler.recordFailure(futureRev, 4_500L)); // nextAttemptMs = 6_500ms -> 1_500ms remaining at t=5_000
        assertEquals(1_500L,
                scheduler.earliestWakeupMs(List.of(capacityBlockedRev, heldRev, futureRev), Set.of(heldRev), 5_000L));
    }

    // --- Phase 3 hardening: reconcileSnapshot commit-failure rollback & WatchDismissSuppressor clear ---

    @Test
    public void reconcilePostCommitFailureNeverInsertsNewKeyOrPoisonsActiveBaseFingerprints() {
        byte[] oldFpExisting = new byte[32]; oldFpExisting[0] = 0x11;
        byte[] newFpExisting = new byte[32]; newFpExisting[0] = 0x22;
        byte[] newFpAdded = new byte[32]; newFpAdded[0] = 0x33;
        byte[] fpUnchanged = new byte[32]; fpUnchanged[0] = 0x44;
        byte[] fpPreserved = new byte[32]; fpPreserved[0] = 0x55;
        byte[] oldMediaFpExisting = new byte[32]; oldMediaFpExisting[0] = 0x61;
        byte[] newMediaFpExisting = new byte[32]; newMediaFpExisting[0] = 0x62;
        byte[] newMediaFpAdded = new byte[32]; newMediaFpAdded[0] = 0x63;
        byte[] mediaFpUnchanged = new byte[32]; mediaFpUnchanged[0] = 0x64;
        byte[] mediaFpPreserved = new byte[32]; mediaFpPreserved[0] = 0x65;

        Map<String, String> previousActive = Map.of(
                "k-existing", "sbn-existing-old",
                "k-preserved", "sbn-preserved-old");
        Map<String, byte[]> previousBaseFingerprints = Map.of(
                "k-existing", oldFpExisting,
                "k-preserved", fpPreserved);
        Map<String, byte[]> previousMediaBaseFingerprints = Map.of(
                "k-existing", oldMediaFpExisting,
                "k-preserved", mediaFpPreserved);
        Map<String, String> previousImageDescriptors = Map.of(
                "k-existing", "old-desc",
                "k-unchanged", "old-unchanged-desc",
                "k-preserved", "preserved-desc");
        Map<String, Long> previousImageContentHashes = Map.of(
                "k-existing", 0x111L,
                "k-unchanged", 0x222L,
                "k-preserved", 0x333L);
        Map<String, String> preservedSnapshotActive = Map.of(
                "k-preserved", "sbn-preserved-refreshed");
        Map<String, String> candidateActive = Map.of(
                "k-existing", "sbn-existing-new",
                "k-new", "sbn-new",
                "k-unchanged", "sbn-unchanged");
        Map<String, byte[]> candidateBaseFingerprints = Map.of(
                "k-existing", newFpExisting,
                "k-new", newFpAdded,
                "k-unchanged", fpUnchanged);
        Map<String, byte[]> candidateMediaBaseFingerprints = Map.of(
                "k-existing", newMediaFpExisting,
                "k-new", newMediaFpAdded,
                "k-unchanged", mediaFpUnchanged);
        Map<String, String> candidateImageDescriptors = Map.of(
                "k-existing", "new-desc",
                "k-new", "new-desc-new",
                "k-unchanged", "unchanged-desc");
        Map<String, Long> candidateImageContentHashes = Map.of(
                "k-existing", 0x444L,
                "k-new", 0x555L,
                "k-unchanged", 0x666L);

        // Simulated commit() failure: durable queue STILL holds only k-existing (old rev), k-unchanged, and k-preserved.
        var failed = NotificationRelayHelpers.resolveReconcilePostCommit(
                Set.of("k-existing", "k-unchanged", "k-preserved"),
                false,
                Set.of("k-existing", "k-new"),
                Set.of("k-unchanged"),
                Set.of(),
                List.of("k-dismissed"),
                previousActive,
                previousBaseFingerprints,
                previousMediaBaseFingerprints,
                previousImageDescriptors,
                previousImageContentHashes,
                preservedSnapshotActive,
                candidateActive,
                candidateBaseFingerprints,
                candidateMediaBaseFingerprints,
                candidateImageDescriptors,
                candidateImageContentHashes);

        assertFalse("Failed commit MUST NOT insert uncommitted k-new into activeBulletins",
                failed.activeBulletins().containsKey("k-new"));
        assertFalse("Failed commit MUST NOT insert uncommitted k-new into activeBaseFingerprints",
                failed.activeBaseFingerprints().containsKey("k-new"));
        assertFalse("Failed commit MUST NOT insert uncommitted k-new into activeMediaBaseFingerprints",
                failed.activeMediaBaseFingerprints().containsKey("k-new"));
        assertFalse("Failed commit MUST NOT insert uncommitted k-new into activeImageDescriptors",
                failed.activeImageDescriptors().containsKey("k-new"));
        assertFalse("Failed commit MUST NOT insert uncommitted k-new into activeImageContentHashes",
                failed.activeImageContentHashes().containsKey("k-new"));
        assertEquals("Failed commit MUST keep previous SBN for k-existing",
                "sbn-existing-old", failed.activeBulletins().get("k-existing"));
        assertArrayEquals("Failed commit MUST NOT poison activeBaseFingerprints for k-existing",
                oldFpExisting, failed.activeBaseFingerprints().get("k-existing"));
        assertArrayEquals("Failed commit MUST NOT poison activeMediaBaseFingerprints for k-existing",
                oldMediaFpExisting, failed.activeMediaBaseFingerprints().get("k-existing"));
        assertEquals("Failed commit MUST NOT poison activeImageDescriptors for k-existing",
                "old-desc", failed.activeImageDescriptors().get("k-existing"));
        assertEquals("Failed commit MUST NOT poison activeImageContentHashes for k-existing",
                Long.valueOf(0x111L), failed.activeImageContentHashes().get("k-existing"));
        assertEquals("Unchanged durable key MUST still warm activeBulletins",
                "sbn-unchanged", failed.activeBulletins().get("k-unchanged"));
        assertArrayEquals("Unchanged durable key MUST still warm activeBaseFingerprints",
                fpUnchanged, failed.activeBaseFingerprints().get("k-unchanged"));
        assertArrayEquals("Unchanged durable key MUST still warm activeMediaBaseFingerprints",
                mediaFpUnchanged, failed.activeMediaBaseFingerprints().get("k-unchanged"));
        assertEquals("Unchanged key must promote its refreshed descriptor",
                "unchanged-desc", failed.activeImageDescriptors().get("k-unchanged"));
        assertEquals("Unchanged key must promote its refreshed content hash",
                Long.valueOf(0x666L), failed.activeImageContentHashes().get("k-unchanged"));
        assertEquals("sbn-preserved-refreshed", failed.activeBulletins().get("k-preserved"));
        assertArrayEquals(fpPreserved, failed.activeBaseFingerprints().get("k-preserved"));
        assertArrayEquals(mediaFpPreserved, failed.activeMediaBaseFingerprints().get("k-preserved"));
        assertEquals("preserved-desc", failed.activeImageDescriptors().get("k-preserved"));
        assertEquals(Long.valueOf(0x333L), failed.activeImageContentHashes().get("k-preserved"));
        assertTrue("Failed commit MUST NOT clear watchDismissSuppressor keys",
                failed.watchDismissKeysToClear().isEmpty());

        // Simulated commit() success: new/updated keys promote AND clear watchDismissSuppressor (including in-place updates).
        var succeeded = NotificationRelayHelpers.resolveReconcilePostCommit(
                Set.of("k-existing", "k-new", "k-unchanged", "k-preserved"),
                true,
                Set.of("k-existing", "k-new"),
                Set.of("k-unchanged"),
                Set.of(),
                List.of("k-dismissed"),
                previousActive,
                previousBaseFingerprints,
                previousMediaBaseFingerprints,
                previousImageDescriptors,
                previousImageContentHashes,
                preservedSnapshotActive,
                candidateActive,
                candidateBaseFingerprints,
                candidateMediaBaseFingerprints,
                candidateImageDescriptors,
                candidateImageContentHashes);

        assertEquals("sbn-existing-new", succeeded.activeBulletins().get("k-existing"));
        assertArrayEquals(newFpExisting, succeeded.activeBaseFingerprints().get("k-existing"));
        assertArrayEquals(newMediaFpExisting, succeeded.activeMediaBaseFingerprints().get("k-existing"));
        assertEquals("new-desc", succeeded.activeImageDescriptors().get("k-existing"));
        assertEquals(Long.valueOf(0x444L), succeeded.activeImageContentHashes().get("k-existing"));
        assertEquals("sbn-new", succeeded.activeBulletins().get("k-new"));
        assertArrayEquals(newFpAdded, succeeded.activeBaseFingerprints().get("k-new"));
        assertArrayEquals(newMediaFpAdded, succeeded.activeMediaBaseFingerprints().get("k-new"));
        assertEquals("new-desc-new", succeeded.activeImageDescriptors().get("k-new"));
        assertEquals(Long.valueOf(0x555L), succeeded.activeImageContentHashes().get("k-new"));
        assertEquals("unchanged-desc", succeeded.activeImageDescriptors().get("k-unchanged"));
        assertEquals(Long.valueOf(0x666L), succeeded.activeImageContentHashes().get("k-unchanged"));
        assertEquals(Set.of("k-dismissed", "k-existing", "k-new"), succeeded.watchDismissKeysToClear());
        assertFalse("Unchanged key should not clear watchDismissSuppressor",
                succeeded.watchDismissKeysToClear().contains("k-unchanged"));
    }

    // --- Phase 3 hardening: reconcileSnapshot invalidateAll & summary retirement generation invalidation ---

    @Test
    public void reconcileInvalidateAllAndSummaryRetirementInvalidateInFlightMediaGenerations() {
        var gens = new NotificationRelayHelpers.KeyGenerationTracker(16);
        var groups = new NotificationRelayHelpers.GroupChildTracker();

        // Simulate reconcileSnapshot(): invalidateAll() rejects pre-reconcile in-flight work while
        // freshly minted deferredMedia generations remain current.
        long preReconcileGenA = gens.nextGeneration("k-a");
        long preReconcileGenB = gens.nextGeneration("k-b");
        gens.invalidateAll();
        assertFalse("Pre-reconcile generation for k-a must be rejected", gens.isCurrent("k-a", preReconcileGenA));
        assertFalse("Pre-reconcile generation for k-b must be rejected", gens.isCurrent("k-b", preReconcileGenB));

        long deferredGenA = gens.nextGeneration("k-a");
        assertTrue("Post-invalidateAll deferredMedia generation must be current", gens.isCurrent("k-a", deferredGenA));
        assertFalse("Pre-reconcile generation must still be rejected after fresh generation",
                gens.isCurrent("k-a", preReconcileGenA));

        // Simulate childless summary still extracting media (not yet active in durable queue) when
        // a non-summary child arrives for the same (pkg, groupKey).
        groups.record("sum-inbox", "com.mail", "inbox", true);
        groups.record("sum-other-group", "com.mail", "promo", true);
        groups.record("sum-other-pkg", "com.chat", "inbox", true);
        long sumInboxGen = gens.nextGeneration("sum-inbox");
        long sumOtherGroupGen = gens.nextGeneration("sum-other-group");
        long sumOtherPkgGen = gens.nextGeneration("sum-other-pkg");
        long childGen = gens.nextGeneration("child-1");

        List<String> retired = NotificationRelayHelpers.invalidateSummariesForGroup(
                groups, gens, "com.mail", "inbox", "child-1");
        assertEquals(List.of("sum-inbox"), retired);
        assertFalse("In-flight summary media generation MUST be invalidated unconditionally on child arrival",
                gens.isCurrent("sum-inbox", sumInboxGen));
        assertTrue("Arriving child generation must remain current", gens.isCurrent("child-1", childGen));
        assertTrue("Summary in different group must remain current", gens.isCurrent("sum-other-group", sumOtherGroupGen));
        assertTrue("Summary in different package must remain current", gens.isCurrent("sum-other-pkg", sumOtherPkgGen));
    }

    // --- Phase 4: Mirror Android Do Not Disturb (mirrorDnd) across all INTERRUPTION_FILTER_* ---

    @Test
    public void mirrorDndMatrixHandlesAllInterruptionFiltersAlarmCategoryAndPriorityMatches() {
        // When mirrorDnd is false, Android DND NEVER forces quiet delivery.
        for (int filter : new int[]{
                NotificationRelayHelpers.INTERRUPTION_FILTER_NONE,
                NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS,
                NotificationRelayHelpers.INTERRUPTION_FILTER_PRIORITY,
                NotificationRelayHelpers.INTERRUPTION_FILTER_ALL,
                NotificationRelayHelpers.INTERRUPTION_FILTER_UNKNOWN}) {
            assertFalse(NotificationRelayHelpers.isQuietByDnd(false, filter, false, "msg"));
            assertFalse(NotificationRelayHelpers.isQuietByDnd(false, filter, false, "alarm"));
        }

        // INTERRUPTION_FILTER_NONE (Total Silence): always quiet, even for alarms or matching priority.
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_NONE, true, "msg"));
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_NONE, true, "alarm"));

        // INTERRUPTION_FILTER_ALARMS: quiet for everything except CATEGORY_ALARM ("alarm").
        assertFalse(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS, false, "alarm"));
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS, true, "msg"));
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS, true, "call"));
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_ALARMS, true, null));

        // INTERRUPTION_FILTER_PRIORITY: quiet ONLY when matchesInterruptionFilter is false.
        assertTrue(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_PRIORITY, false, "msg"));
        assertFalse(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_PRIORITY, true, "msg"));
        assertFalse(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_PRIORITY, null, "msg"));

        // INTERRUPTION_FILTER_ALL and INTERRUPTION_FILTER_UNKNOWN: normal alerting.
        assertFalse(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_ALL, false, "msg"));
        assertFalse(NotificationRelayHelpers.isQuietByDnd(
                true, NotificationRelayHelpers.INTERRUPTION_FILTER_UNKNOWN, false, "msg"));

        // Integration with resolveAlerting(..., dndQuiet, ...).
        var defaults = NotificationRelaySettings.AppWatchPreferences.DEFAULT;
        var quietDecision = NotificationRelayHelpers.resolveAlerting(
                false, false, false, true, defaults, false, false, false);
        assertFalse(quietDecision.shouldPlayLightsAndSirens());
        assertFalse(quietDecision.includesSound());
        assertFalse(quietDecision.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE, quietDecision.interruptionLevel());
        assertFalse(quietDecision.suppressDelayForForwardedBulletins());
        assertEquals(BulletinDistributorCodec.UPDATE_TYPE_ADD, quietDecision.updateType());

        var alarmAllowedDecision = NotificationRelayHelpers.resolveAlerting(
                false, false, false, false, defaults, false, false, true);
        assertTrue(alarmAllowedDecision.shouldPlayLightsAndSirens());
        assertTrue(alarmAllowedDecision.includesSound());
        assertTrue(alarmAllowedDecision.turnsOnDisplay());
        assertEquals(BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE, alarmAllowedDecision.interruptionLevel());
        assertTrue(alarmAllowedDecision.suppressDelayForForwardedBulletins());
    }

    // --- PR #61 hardening: missing-image decisions, preserved failed media, and mediaBaseFingerprint ---

    @Test
    public void evaluateMissingImageUpdateCoversAllBranches() {
        // Text-only re-alert (not a mediaUpdateCandidate): must upsert normally.
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        false, true, false, false, true, true));

        // Text + image change (not a mediaUpdateCandidate) with failed image: must still upsert text.
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        false, true, false, true, true, true));

        // Image removal on an active card (no image source anymore): must upsert so stale image clears.
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, false, true, true));
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, false, false, false));

        // Avatar / PendingIntent refresh when image bytes ARE present: must upsert normally.
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, true, true, true, true));
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, true, true, false, false));

        // Brand-new card (not yet active): must upsert even if image extraction failed.
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, false, false, true, true, true));
        assertEquals(NotificationRelayHelpers.MissingImageAction.UPSERT,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        false, false, false, true, true, true));

        // Failed/ineligible image on an active card when images are enabled and extraction was attempted:
        // preserve active card and record the failed source to prevent retry loops.
        assertEquals(NotificationRelayHelpers.MissingImageAction.PRESERVE_AND_RECORD_FAILED_SOURCE,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, true, true, true));

        // Executor saturation (imageAttempted == false) on an active card: preserve without advancing source.
        assertEquals(NotificationRelayHelpers.MissingImageAction.PRESERVE_FOR_RETRY,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, true, false, true));

        // Mid-flight includeImages toggled off (includeImagesNow == false): preserve for retry without poisoning.
        assertEquals(NotificationRelayHelpers.MissingImageAction.PRESERVE_FOR_RETRY,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, true, true, false));
        assertEquals(NotificationRelayHelpers.MissingImageAction.PRESERVE_FOR_RETRY,
                NotificationRelayHelpers.evaluateMissingImageUpdate(
                        true, true, false, true, false, false));
    }

    @Test
    public void reconcilePostCommitPreservesFailedMediaCardClonesFingerprintsAndKeepsPreviousContentHash() {
        byte[] prevBaseA = new byte[32]; prevBaseA[0] = 0x11;
        byte[] prevMediaA = new byte[32]; prevMediaA[0] = 0x12;
        byte[] candBaseA = new byte[32]; candBaseA[0] = 0x21;
        byte[] candMediaA = new byte[32]; candMediaA[0] = 0x22;
        byte[] expectedCandBaseA = candBaseA.clone();
        byte[] expectedCandMediaA = candMediaA.clone();

        byte[] prevBaseB = new byte[32]; prevBaseB[0] = 0x31;
        byte[] prevMediaB = new byte[32]; prevMediaB[0] = 0x32;
        byte[] expectedPrevBaseB = prevBaseB.clone();
        byte[] expectedPrevMediaB = prevMediaB.clone();

        Map<String, String> previousActive = Map.of(
                "k-failed", "sbn-old-a",
                "k-failed-fallback", "sbn-old-b");
        Map<String, byte[]> previousBaseFingerprints = Map.of(
                "k-failed", prevBaseA,
                "k-failed-fallback", prevBaseB);
        Map<String, byte[]> previousMediaBaseFingerprints = Map.of(
                "k-failed", prevMediaA,
                "k-failed-fallback", prevMediaB);
        Map<String, String> previousImageDescriptors = Map.of(
                "k-failed", "pic-bmp:old-a",
                "k-failed-fallback", "pic-bmp:old-b");
        Map<String, Long> previousImageContentHashes = Map.of(
                "k-failed", 0xAAAA_1111L,
                "k-failed-fallback", 0xBBBB_2222L);

        Map<String, String> candidateActive = Map.of("k-failed", "sbn-refreshed-a");
        Map<String, byte[]> candidateBaseFingerprints = Map.of("k-failed", candBaseA);
        Map<String, byte[]> candidateMediaBaseFingerprints = Map.of("k-failed", candMediaA);
        Map<String, String> candidateImageDescriptors = new java.util.HashMap<>();
        candidateImageDescriptors.put("k-failed", "pic-icon:failed-a");
        candidateImageDescriptors.put("k-failed-fallback", null);
        Map<String, Long> candidateImageContentHashes = new java.util.HashMap<>();
        candidateImageContentHashes.put("k-failed", null);
        candidateImageContentHashes.put("k-failed-fallback", null);

        var projected = NotificationRelayHelpers.resolveReconcilePostCommit(
                Set.of("k-failed", "k-failed-fallback"),
                false,
                Set.of(),
                Set.of(),
                Set.of("k-failed", "k-failed-fallback"),
                List.of("k-failed"),
                previousActive,
                previousBaseFingerprints,
                previousMediaBaseFingerprints,
                previousImageDescriptors,
                previousImageContentHashes,
                Map.of(),
                candidateActive,
                candidateBaseFingerprints,
                candidateMediaBaseFingerprints,
                candidateImageDescriptors,
                candidateImageContentHashes);

        // Mutate and wipe all caller arrays (matching PreparedPost.clear() in finally) to prove cloning.
        Arrays.fill(prevBaseA, (byte) 0);
        Arrays.fill(prevMediaA, (byte) 0);
        Arrays.fill(candBaseA, (byte) 0);
        Arrays.fill(candMediaA, (byte) 0);
        Arrays.fill(prevBaseB, (byte) 0);
        Arrays.fill(prevMediaB, (byte) 0);

        assertEquals("sbn-refreshed-a", projected.activeBulletins().get("k-failed"));
        assertArrayEquals("Candidate baseFingerprint must be cloned independently of wipe",
                expectedCandBaseA, projected.activeBaseFingerprints().get("k-failed"));
        assertArrayEquals("Candidate mediaBaseFingerprint must be cloned independently of wipe",
                expectedCandMediaA, projected.activeMediaBaseFingerprints().get("k-failed"));
        assertEquals("Failed image descriptor must be recorded",
                "pic-icon:failed-a", projected.activeImageDescriptors().get("k-failed"));
        assertEquals("Previously delivered photo content hash must never be clobbered by null",
                Long.valueOf(0xAAAA_1111L), projected.activeImageContentHashes().get("k-failed"));

        assertEquals("sbn-old-b", projected.activeBulletins().get("k-failed-fallback"));
        assertArrayEquals("Fallback previous baseFingerprint must be cloned independently of wipe",
                expectedPrevBaseB, projected.activeBaseFingerprints().get("k-failed-fallback"));
        assertArrayEquals("Fallback previous mediaBaseFingerprint must be cloned independently of wipe",
                expectedPrevMediaB, projected.activeMediaBaseFingerprints().get("k-failed-fallback"));
        assertEquals("Null candidate descriptor must fall back to previous descriptor",
                "pic-bmp:old-b", projected.activeImageDescriptors().get("k-failed-fallback"));
        assertEquals("Fallback previous photo content hash must be preserved",
                Long.valueOf(0xBBBB_2222L), projected.activeImageContentHashes().get("k-failed-fallback"));
        assertTrue("Preserved failed media keys must not clear watchDismissSuppressor without commit",
                projected.watchDismissKeysToClear().isEmpty());
    }

    @Test
    public void mediaBaseFingerprintIgnoresLatestMediaMetadataOnSameMessageButChangesOnNewMessage() {
        var textOnly = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_001_000L, "Alice", "tel:+15551234", "alice",
                null, null, "Alice", false, 1);
        var attachedMedia = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_001_000L, "Alice", "tel:+15551234", "alice",
                "image/jpeg", "content://chat/photo/1", "Alice", false, 1);
        var updatedMediaUri = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_001_000L, "Alice", "tel:+15551234", "alice",
                "image/png", "content://chat/photo/2", "Alice", false, 1);
        var nextMessageByCount = new NotificationRelayHelpers.MessagingSummary(
                true, 2, 1_700_000_001_000L, "Alice", "tel:+15551234", "alice",
                null, null, "Alice", false, 1);
        var nextMessageByTimestamp = new NotificationRelayHelpers.MessagingSummary(
                true, 1, 1_700_000_002_000L, "Alice", "tel:+15551234", "alice",
                null, null, "Alice", false, 1);

        var inputTextOnly = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_001_000L, textOnly);
        var inputAttachedSamePostTime = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_001_000L, attachedMedia);
        var inputAttachedBumpedPostTime = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_005_000L, attachedMedia);
        var inputUpdatedUri = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_006_000L, updatedMediaUri);
        var inputNextCount = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_001_000L, nextMessageByCount);
        var inputNextTimestamp = new NotificationRelayHelpers.FingerprintInput(
                "Alice", null, "Photo", "WhatsApp", true, List.of("Mark read"), 0,
                1_700_000_001_000L, nextMessageByTimestamp);

        byte[] mediaBaseTextOnly = NotificationRelayHelpers.computeMediaBaseFingerprint(inputTextOnly);
        assertArrayEquals("Same-message media attach must keep computeMediaBaseFingerprint stable",
                mediaBaseTextOnly,
                NotificationRelayHelpers.computeMediaBaseFingerprint(inputAttachedSamePostTime));
        assertArrayEquals("Same-message media attach with postTime bump must keep computeMediaBaseFingerprint stable",
                mediaBaseTextOnly,
                NotificationRelayHelpers.computeMediaBaseFingerprint(inputAttachedBumpedPostTime));
        assertArrayEquals("Changing latestDataMime/latestDataUri on same message must keep computeMediaBaseFingerprint stable",
                mediaBaseTextOnly,
                NotificationRelayHelpers.computeMediaBaseFingerprint(inputUpdatedUri));

        assertFalse("Base fingerprint must still distinguish latestDataMime/latestDataUri",
                Arrays.equals(
                        NotificationRelayHelpers.computeBaseFingerprint(inputTextOnly),
                        NotificationRelayHelpers.computeBaseFingerprint(inputAttachedSamePostTime)));
        assertFalse("Full fingerprint must still distinguish latestDataMime/latestDataUri",
                Arrays.equals(
                        NotificationRelayHelpers.computeFingerprint(inputTextOnly, null),
                        NotificationRelayHelpers.computeFingerprint(inputAttachedSamePostTime, null)));

        assertFalse("New message with incremented messageCount must change computeMediaBaseFingerprint",
                Arrays.equals(mediaBaseTextOnly,
                        NotificationRelayHelpers.computeMediaBaseFingerprint(inputNextCount)));
        assertFalse("New message with newer latestTimestampMs must change computeMediaBaseFingerprint",
                Arrays.equals(mediaBaseTextOnly,
                        NotificationRelayHelpers.computeMediaBaseFingerprint(inputNextTimestamp)));
    }
}
