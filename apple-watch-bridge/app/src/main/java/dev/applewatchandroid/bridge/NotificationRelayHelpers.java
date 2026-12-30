package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java notification extraction, policy, deduplication, retry, suppression, and media cache
 * primitives shared by {@link AppleWatchNotificationListenerService} and
 * {@link NotificationImageExtractor}.
 *
 * <p>Kept free of Android framework runtime dependencies so every state transition and edge case
 * is directly unit-tested on the JVM without Robolectric.</p>
 */
final class NotificationRelayHelpers {

    static final int WATCH_CARD_SURFACE_COLOR = 0xFF1C1C1E;
    static final int MAX_AVATAR_PNG_BYTES = 24_576;
    static final int MIN_LARGE_ICON_EDGE = 64;
    static final long SNOOZE_DURATION_MS = 900_000L;
    static final long WATCH_DISMISS_ECHO_TTL_MS = 10_000L;
    static final int WATCH_DISMISS_ECHO_MAX_ENTRIES = 64;
    static final int SCREEN_ON_SUPPRESSED_MAX_ENTRIES = 256;
    static final int MEDIA_CACHE_MAX_ENTRIES = 32;
    static final int MEDIA_CACHE_MAX_TOTAL_BYTES = 1_048_576;
    static final int GENERATION_MAX_ENTRIES = 512;
    static final int GROUP_TRACKER_MAX_ENTRIES = 1024;
    static final long[] RETRY_BACKOFF_MS = {2_000L, 5_000L, 15_000L, 30_000L};
    static final int MAX_ATTEMPTS_PER_EPOCH = RETRY_BACKOFF_MS.length;

    // Pure-Java equivalents of NotificationListenerService.INTERRUPTION_FILTER_* for JVM testing.
    static final int INTERRUPTION_FILTER_UNKNOWN = 0;
    static final int INTERRUPTION_FILTER_ALL = 1;
    static final int INTERRUPTION_FILTER_PRIORITY = 2;
    static final int INTERRUPTION_FILTER_NONE = 3;
    static final int INTERRUPTION_FILTER_ALARMS = 4;

    private static final int FINGERPRINT_VERSION = 4;

    private NotificationRelayHelpers() {
    }

    /** Candidate free-form reply action from primary {@code notification.actions} or {@code WearableExtender}. */
    record ReplyCandidate<T>(
            T payload,
            boolean fromWearableExtender,
            boolean semanticReply,
            boolean authenticationRequired,
            String resultKey,
            String title,
            Object intentKey) { }

    /**
     * Selects the unique reply target using deterministic tier priority:
     * <ol>
     *   <li>Primary {@code notification.actions} with {@code SEMANTIC_ACTION_REPLY}</li>
     *   <li>{@code WearableExtender.getActions()} with {@code SEMANTIC_ACTION_REPLY}</li>
     *   <li>Primary {@code notification.actions} with free-form {@code RemoteInput}</li>
     *   <li>{@code WearableExtender.getActions()} with free-form {@code RemoteInput}</li>
     * </ol>
     *
     * <p>Authentication-required actions are always excluded. Within the highest non-empty tier,
     * duplicates sharing {@code (intentKey, resultKey)} or {@code (resultKey, normalizedTitle)}
     * collapse cleanly; genuinely ambiguous distinct candidates fail closed ({@code null}).</p>
     */
    static <T> T selectUniqueReplyCandidate(List<ReplyCandidate<T>> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        List<ReplyCandidate<T>> tier1PrimarySemantic = new ArrayList<>();
        List<ReplyCandidate<T>> tier2WearableSemantic = new ArrayList<>();
        List<ReplyCandidate<T>> tier3PrimaryFreeForm = new ArrayList<>();
        List<ReplyCandidate<T>> tier4WearableFreeForm = new ArrayList<>();

        for (ReplyCandidate<T> c : candidates) {
            if (c == null || c.payload() == null || c.authenticationRequired()
                    || c.intentKey() == null || c.resultKey() == null || c.resultKey().isBlank()) {
                continue;
            }
            if (!c.fromWearableExtender() && c.semanticReply()) {
                tier1PrimarySemantic.add(c);
            } else if (c.fromWearableExtender() && c.semanticReply()) {
                tier2WearableSemantic.add(c);
            } else if (!c.fromWearableExtender()) {
                tier3PrimaryFreeForm.add(c);
            } else {
                tier4WearableFreeForm.add(c);
            }
        }

        List<ReplyCandidate<T>> winningTier;
        if (!tier1PrimarySemantic.isEmpty()) {
            winningTier = tier1PrimarySemantic;
        } else if (!tier2WearableSemantic.isEmpty()) {
            winningTier = tier2WearableSemantic;
        } else if (!tier3PrimaryFreeForm.isEmpty()) {
            winningTier = tier3PrimaryFreeForm;
        } else if (!tier4WearableFreeForm.isEmpty()) {
            winningTier = tier4WearableFreeForm;
        } else {
            return null;
        }

        List<ReplyCandidate<T>> unique = new ArrayList<>();
        for (ReplyCandidate<T> candidate : winningTier) {
            boolean duplicate = false;
            String candKey = normalizeKey(candidate.resultKey());
            String candTitle = normalizeTitle(candidate.title());
            for (ReplyCandidate<T> existing : unique) {
                String existingKey = normalizeKey(existing.resultKey());
                if (Objects.equals(candidate.intentKey(), existing.intentKey())
                        && candKey.equals(existingKey)) {
                    duplicate = true;
                    break;
                }
                if (candKey.equals(existingKey)
                        && candTitle.equals(normalizeTitle(existing.title()))) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                unique.add(candidate);
            }
        }
        return unique.size() == 1 ? unique.get(0).payload() : null;
    }

    static String normalizeTitle(String title) {
        return title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeKey(String key) {
        return key == null ? "" : key.trim();
    }

    /** Minimal message descriptor used to validate latest-message-only image selection (Bug #4). */
    record MessageMediaCandidate(String mimeType, String uriString) { }

    /**
     * Inspects ONLY the latest message ({@code messages.get(messages.size() - 1)}) for an
     * {@code image/*} {@code content://} URI, never falling back to older chat messages.
     */
    static String selectLatestMessagingImageUri(List<MessageMediaCandidate> messages) {
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        MessageMediaCandidate latest = messages.get(messages.size() - 1);
        if (latest == null || latest.uriString() == null || latest.mimeType() == null) {
            return null;
        }
        if (!latest.uriString().startsWith("content://")) {
            return null;
        }
        if (!latest.mimeType().regionMatches(true, 0, "image/", 0, 6)) {
            return null;
        }
        return latest.uriString();
    }

    /** Bounded source classification for notification media diagnostics. */
    enum ImageSourceKind {
        PICTURE_BITMAP("pic_bmp"),
        PICTURE_ICON("pic_icon"),
        MESSAGING_URI("msg_uri"),
        LARGE_ICON("large_icon"),
        NONE("none");

        final String code;

        ImageSourceKind(String code) {
            this.code = code;
        }
    }

    static final String IMAGE_SOURCE_PICTURE_BITMAP = "pic-bmp:";
    static final String IMAGE_SOURCE_PICTURE_ICON = "pic-icon:";
    static final String IMAGE_SOURCE_MESSAGING_URI = "msg-uri:";
    static final String IMAGE_SOURCE_LARGE_ICON = "large-icon:";

    static ImageSourceKind imageSourceKind(String descriptor) {
        if (descriptor == null) return ImageSourceKind.NONE;
        if (descriptor.startsWith(IMAGE_SOURCE_PICTURE_BITMAP)) return ImageSourceKind.PICTURE_BITMAP;
        if (descriptor.startsWith(IMAGE_SOURCE_PICTURE_ICON)) return ImageSourceKind.PICTURE_ICON;
        if (descriptor.startsWith(IMAGE_SOURCE_MESSAGING_URI)) return ImageSourceKind.MESSAGING_URI;
        if (descriptor.startsWith(IMAGE_SOURCE_LARGE_ICON)) return ImageSourceKind.LARGE_ICON;
        return ImageSourceKind.NONE;
    }

    /**
     * A large icon is only used as a body image when it is photo-like (non-square with at least
     * a 5% aspect difference) and larger than an app/contact badge. Android scales posted large
     * icons to the right-icon box (for example 107x80 on a Pixel), and launcher/adapter icons
     * can be large squares (324x324 / 432x432 on xxhdpi/xxxhdpi), so all square icons are
     * rejected.
     */
    static boolean isUsableLargeIconDimensions(int width, int height) {
        if (width < 1 || height < 1) return false;
        int max = Math.max(width, height);
        int min = Math.min(width, height);
        if (max < MIN_LARGE_ICON_EDGE) return false;
        return (long) (max - min) * 20L >= (long) min;
    }

    /** Closed allowlist of content-free image-drop reasons exposed to diagnostics. */
    enum ImageDropReason {
        NO_SOURCE("no_source", false),
        INELIGIBLE("ineligible", false),
        TOO_SMALL("too_small", false),
        UNSUPPORTED_URI("unsupported_uri", true),
        DECODE_FAILED("decode_failed", true),
        ENCODE_FAILED("encode_failed", true),
        TOO_LARGE("too_large", true),
        FAILED("failed", true);

        final String code;
        final boolean reportable;

        ImageDropReason(String code, boolean reportable) {
            this.code = code;
            this.reportable = reportable;
        }
    }

    /** Content-only 64-bit hash used to detect same-dimension image updates in memory. */
    static long imageContentHash(byte[] bytes) {
        long hash = 0xcbf29ce484222325L;
        if (bytes != null) {
            for (byte b : bytes) {
                hash ^= (b & 0xff);
                hash *= 0x100000001b3L;
            }
        }
        return hash;
    }

    /**
     * Detects an image-only update of an already-active card. A changed descriptor or changed
     * image content hash qualifies even when the candidate descriptor collision (e.g. same-size
     * TYPE_BITMAP/TYPE_DATA icons) would otherwise hide it.
     */
    static boolean isMediaOnlyUpdate(
            boolean mediaUpdateCandidate,
            boolean activeCard,
            String activeDescriptor,
            String candidateDescriptor,
            Long activeContentHash,
            Long candidateContentHash) {
        if (!mediaUpdateCandidate || !activeCard) {
            return false;
        }
        boolean descriptorChanged = !Objects.equals(activeDescriptor, candidateDescriptor);
        boolean contentChanged = candidateContentHash != null
                && !Objects.equals(activeContentHash, candidateContentHash);
        return descriptorChanged || contentChanged;
    }

    /** Resolution for a notification update whose image bytes are absent. */
    enum MissingImageAction {
        UPSERT,
        PRESERVE_AND_RECORD_FAILED_SOURCE,
        PRESERVE_FOR_RETRY
    }

    /**
     * Decides whether an update with no extracted image bytes should upsert normally, preserve
     * the existing active card while recording a failed/ineligible image source, or preserve the
     * active card without advancing state so a subsequent pass can retry.
     */
    static MissingImageAction evaluateMissingImageUpdate(
            boolean mediaUpdateCandidate,
            boolean activeCard,
            boolean imageBytesPresent,
            boolean hadImageSource,
            boolean imageAttempted,
            boolean includeImagesNow) {
        if (!mediaUpdateCandidate || !activeCard || imageBytesPresent) {
            return MissingImageAction.UPSERT;
        }
        if (!hadImageSource) {
            return MissingImageAction.UPSERT;
        }
        if (!includeImagesNow || !imageAttempted) {
            return MissingImageAction.PRESERVE_FOR_RETRY;
        }
        return MissingImageAction.PRESERVE_AND_RECORD_FAILED_SOURCE;
    }

    static String imageAttachedCode(ImageSourceKind source, byte[] bytes) {
        boolean png = bytes != null && bytes.length >= 4
                && bytes[0] == (byte) 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G';
        int kilobytes = bytes == null ? 0 : Math.max(1, (bytes.length + 1023) / 1024);
        String prefix = source == null || source == ImageSourceKind.NONE ? "img" : source.code;
        return prefix + "_" + (png ? "png" : "jpeg") + "_" + kilobytes + "k";
    }

    static String imageDroppedCode(ImageSourceKind source, ImageDropReason reason) {
        String prefix = source == null || source == ImageSourceKind.NONE ? "img" : source.code;
        ImageDropReason safe = reason == null ? ImageDropReason.FAILED : reason;
        return prefix + "_" + safe.code;
    }

    /**
     * Porter-Duff {@code SRC_OVER} compositing of one ARGB pixel onto an opaque surface color
     * (e.g. {@link #WATCH_CARD_SURFACE_COLOR}), preventing pitch-black boxes on transparent stickers.
     */
    static int compositePixelOverSurface(int argb, int surfaceRgb) {
        int alpha = (argb >>> 24) & 0xFF;
        if (alpha == 0xFF) {
            return argb;
        }
        int bgR = (surfaceRgb >>> 16) & 0xFF;
        int bgG = (surfaceRgb >>> 8) & 0xFF;
        int bgB = surfaceRgb & 0xFF;
        if (alpha == 0) {
            return 0xFF000000 | (bgR << 16) | (bgG << 8) | bgB;
        }
        int fgR = (argb >>> 16) & 0xFF;
        int fgG = (argb >>> 8) & 0xFF;
        int fgB = argb & 0xFF;
        int invAlpha = 255 - alpha;
        int outR = (fgR * alpha + bgR * invAlpha + 127) / 255;
        int outG = (fgG * alpha + bgG * invAlpha + 127) / 255;
        int outB = (fgB * alpha + bgB * invAlpha + 127) / 255;
        return 0xFF000000 | (outR << 16) | (outG << 8) | outB;
    }

    /** MessagingStyle metadata extracted from {@code Notification.extras}. */
    record MessagingSummary(
            boolean isMessagingStyle,
            int messageCount,
            long latestTimestampMs,
            String latestSenderName,
            String latestSenderUri,
            String latestSenderKey,
            String latestDataMime,
            String latestDataUri,
            String conversationTitle,
            boolean isGroupConversation,
            int participantCount) {
        static final MessagingSummary NONE = new MessagingSummary(
                false, 0, 0L, null, null, null, null, null, null, false, 0);
    }

    /** Inputs for deterministic bulletin change fingerprinting. */
    record FingerprintInput(
            String title,
            String subtitle,
            String text,
            String appName,
            boolean reply,
            List<String> actionTitles,
            int alertFlags,
            long postTimeMs,
            MessagingSummary messaging) { }

    /**
     * Computes a deterministic content fingerprint independent of raw image bytes (used for
     * screen-on suppression tracking and image-toggle reconciliation stability).
     */
    static byte[] computeBaseFingerprint(FingerprintInput input) {
        return computeFingerprintInternal(input, null, false, true);
    }

    /**
     * Computes a postTime-independent base fingerprint (content, actions, messaging summary)
     * used only to detect quiet image-only updates when Android bumps {@code postTime} on every
     * {@code NotificationManager.notify()} call.
     */
    static byte[] computeMediaBaseFingerprint(FingerprintInput input) {
        return computeFingerprintInternal(input, null, false, false);
    }

    /**
     * Computes the full notification fingerprint including {@code postTimeMs}, MessagingStyle
     * message count/timestamp/media URI/MIME (Bug #3), and image bytes when attached.
     */
    static byte[] computeFingerprint(FingerprintInput input, byte[] image) {
        return computeFingerprintInternal(input, image, true, true);
    }

    private static byte[] computeFingerprintInternal(
            FingerprintInput in,
            byte[] image,
            boolean includeImageBytes,
            boolean includePostTime) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(FINGERPRINT_VERSION);
            writeLengthPrefixedUtf8(out, in.title());
            writeLengthPrefixedUtf8(out, in.subtitle());
            writeLengthPrefixedUtf8(out, in.text());
            writeLengthPrefixedUtf8(out, in.appName());
            out.writeBoolean(in.reply());
            List<String> titles = in.actionTitles() == null ? List.of() : in.actionTitles();
            out.writeInt(titles.size());
            for (String actionTitle : titles) {
                writeLengthPrefixedUtf8(out, actionTitle);
            }
            out.writeInt(in.alertFlags());
            out.writeLong(includePostTime ? in.postTimeMs() : 0L);
            MessagingSummary msg = in.messaging() == null ? MessagingSummary.NONE : in.messaging();
            out.writeBoolean(msg.isMessagingStyle());
            out.writeInt(msg.messageCount());
            out.writeLong(msg.latestTimestampMs());
            if (includePostTime) {
                out.writeBoolean(msg.latestDataMime() != null && !msg.latestDataMime().isBlank());
                writeLengthPrefixedUtf8(out, msg.latestDataMime());
                out.writeBoolean(msg.latestDataUri() != null && !msg.latestDataUri().isBlank());
                writeLengthPrefixedUtf8(out, msg.latestDataUri());
            }
            byte[] serialized = bytes.toByteArray();
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                digest.update(serialized);
                if (includeImageBytes) {
                    digest.update((byte) (image != null ? 1 : 0));
                    if (image != null) {
                        digest.update(image);
                    }
                }
                return digest.digest();
            } finally {
                Arrays.fill(serialized, (byte) 0);
            }
        } catch (Exception impossible) {
            throw new IllegalStateException("Notification fingerprint calculation failed", impossible);
        }
    }

    private static void writeLengthPrefixedUtf8(DataOutputStream out, String value) throws Exception {
        byte[] encoded = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        try {
            out.writeInt(encoded.length);
            out.write(encoded);
        } finally {
            Arrays.fill(encoded, (byte) 0);
        }
    }

    /**
     * Resolves {@code BLTPBBulletin.threadID} (tag 39):
     * {@code shortcutId} -> {@code pkg + ":" + notificationGroup} -> {@code androidKey} (bounded).
     */
    static String resolveThreadId(String shortcutId, String notificationGroup, String pkg, String androidKey) {
        if (shortcutId != null && !shortcutId.isBlank()) {
            return NotificationTextContent.limitUtf8(shortcutId, 512);
        }
        if (notificationGroup != null && !notificationGroup.isBlank()) {
            String prefix = (pkg == null || pkg.isBlank()) ? "" : pkg.trim() + ":";
            return NotificationTextContent.limitUtf8(prefix + notificationGroup.trim(), 512);
        }
        if (androidKey != null && !androidKey.isBlank()) {
            return NotificationTextContent.limitUtf8(androidKey, 512);
        }
        return null;
    }

    /**
     * Builds a bounded {@link BulletinDistributorCodec.CommunicationContext} (tag 58) for
     * {@code MessagingStyle} notifications.
     */
    static BulletinDistributorCodec.CommunicationContext buildCommunicationContext(
            String pkg,
            String appName,
            String threadId,
            MessagingSummary messaging) {
        if (messaging == null || !messaging.isMessagingStyle() || !NotificationRelayPolicy.validPackage(pkg)) {
            return null;
        }
        String senderName = limitOptional(messaging.latestSenderName(), 256);
        String senderKey = limitOptional(messaging.latestSenderKey(), 256);
        String serviceName = limitOptional(appName, 256);
        String handle = null;
        int handleType = 0;
        String rawUri = messaging.latestSenderUri();
        if (rawUri != null && !rawUri.isBlank()) {
            String trimmed = rawUri.trim();
            if (trimmed.regionMatches(true, 0, "tel:", 0, 4)) {
                handle = limitOptional(trimmed.substring(4), 256);
                handleType = 2;
            } else if (trimmed.regionMatches(true, 0, "mailto:", 0, 7)) {
                handle = limitOptional(trimmed.substring(7), 256);
                handleType = 1;
            } else {
                handle = limitOptional(trimmed, 256);
                handleType = 0;
            }
        }
        if (handle == null) {
            handle = senderKey != null ? senderKey : senderName;
            handleType = 0;
        }
        BulletinDistributorCodec.Contact sender = null;
        if (handle != null || senderName != null || senderKey != null) {
            sender = new BulletinDistributorCodec.Contact(
                    handle,
                    handleType,
                    serviceName,
                    senderName,
                    null,
                    null,
                    false,
                    null,
                    senderKey);
        }
        int recipientCount = messaging.isGroupConversation()
                ? Math.max(2, messaging.participantCount())
                : Math.max(1, messaging.participantCount());
        return new BulletinDistributorCodec.CommunicationContext(
                limitOptional(threadId, 512),
                pkg,
                null,
                limitOptional(messaging.conversationTitle(), 256),
                sender,
                List.of(),
                null,
                null,
                null,
                Boolean.FALSE,
                recipientCount,
                null,
                null,
                null,
                List.of());
    }

    private static String limitOptional(String value, int maxBytes) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String limited = NotificationTextContent.limitUtf8(value, maxBytes);
        return limited.isEmpty() ? null : limited;
    }

    /** Resolved Watch delivery alerting parameters for one bulletin revision. */
    record AlertingDecision(
            boolean shouldPlayLightsAndSirens,
            boolean includesSound,
            boolean turnsOnDisplay,
            int interruptionLevel,
            boolean suppressDelayForForwardedBulletins,
            int updateType) { }

    /** Framework-independent notification attributes for eligibility and transition decisions (Bugs #11, #15, #17). */
    record EligibilityInput(
            String packageName,
            String bridgePackageName,
            boolean localProbe,
            boolean ongoing,
            boolean foregroundService,
            boolean groupSummary,
            boolean hasGroupChild,
            boolean localOnly,
            String category,
            int progressMax,
            boolean nativeTimerAlert,
            boolean rankingSuspendedOrAmbient,
            boolean rankingImportanceAtMostMin,
            boolean rankingSuppressedFromNotificationList) { }

    /** Deterministic action for an incoming {@code onNotificationPosted} event. */
    enum PostAction {
        FORWARD,
        SKIP_SCREEN_ON,
        REMOVE_ACTIVE,
        IGNORE
    }

    static boolean isEligibleSource(EligibilityInput input) {
        if (input == null) {
            return false;
        }
        if (input.ongoing() || input.foregroundService() || input.localOnly()) {
            return false;
        }
        // Bug #17: drop FLAG_GROUP_SUMMARY ONLY when an active non-summary child exists for (pkg, groupKey).
        if (input.groupSummary() && input.hasGroupChild()) {
            return false;
        }
        String pkg = input.packageName();
        if (pkg == null || pkg.isBlank()) {
            return false;
        }
        if (!input.localProbe()) {
            if (pkg.equals(input.bridgePackageName())
                    || NotificationRelaySettings.COMPANION_PACKAGE.equals(pkg)
                    || "android".equals(pkg)
                    || "com.android.systemui".equals(pkg)) {
                return false;
            }
            if ("progress".equals(input.category())
                    || "transport".equals(input.category())
                    || "service".equals(input.category())
                    || "sys".equals(input.category())) {
                return false;
            }
            if (input.progressMax() > 0) {
                return false;
            }
        }
        return true;
    }

    static boolean isNotificationEligible(EligibilityInput input, NotificationRelayPolicy policy) {
        if (policy == null || !isEligibleSource(input) || input.nativeTimerAlert()) {
            return false;
        }
        if (input.rankingSuspendedOrAmbient()
                || input.rankingImportanceAtMostMin()
                || input.rankingSuppressedFromNotificationList()) {
            return false;
        }
        return policy.allows(input.packageName());
    }

    static PostAction evaluatePostTransition(
            EligibilityInput input,
            NotificationRelayPolicy policy,
            boolean phoneUnlocked,
            boolean currentlyActiveOnWatch) {
        if (!isNotificationEligible(input, policy)) {
            return currentlyActiveOnWatch ? PostAction.REMOVE_ACTIVE : PostAction.IGNORE;
        }
        if (phoneUnlocked && policy.screenOnMode() == NotificationRelayPolicy.ScreenOnMode.SKIP) {
            return PostAction.SKIP_SCREEN_ON;
        }
        return PostAction.FORWARD;
    }

    static boolean isTimeSensitiveSource(String category, boolean hasFullScreenIntent, int rankingImportance) {
        if ("alarm".equals(category) || "call".equals(category)) {
            return true;
        }
        // NotificationManager.IMPORTANCE_HIGH == 4
        return hasFullScreenIntent && rankingImportance >= 4;
    }

    /**
     * Resolves whether Android Do Not Disturb should downgrade a mirrored notification to quiet
     * (passive) delivery on Watch when {@code mirrorDnd} is enabled.
     *
     * <ul>
     *   <li>{@link #INTERRUPTION_FILTER_NONE} (Total Silence): always quiet.</li>
     *   <li>{@link #INTERRUPTION_FILTER_ALARMS}: quiet unless {@code category} is {@code "alarm"}.</li>
     *   <li>{@link #INTERRUPTION_FILTER_PRIORITY}: quiet when {@code matchesInterruptionFilter} is {@code false}.</li>
     *   <li>{@link #INTERRUPTION_FILTER_ALL} / {@link #INTERRUPTION_FILTER_UNKNOWN}: normal alerting.</li>
     * </ul>
     */
    static boolean isQuietByDnd(
            boolean mirrorDnd,
            int interruptionFilter,
            Boolean matchesInterruptionFilter,
            String category) {
        if (!mirrorDnd) {
            return false;
        }
        return switch (interruptionFilter) {
            case INTERRUPTION_FILTER_NONE -> true;
            case INTERRUPTION_FILTER_ALARMS -> !"alarm".equals(category);
            case INTERRUPTION_FILTER_PRIORITY -> Boolean.FALSE.equals(matchesInterruptionFilter);
            case INTERRUPTION_FILTER_ALL, INTERRUPTION_FILTER_UNKNOWN -> false;
            default -> false;
        };
    }

    /**
     * Resolves {@code shouldPlayLightsAndSirens}, {@code includesSound}, {@code turnsOnDisplay},
     * {@code interruptionLevel}, {@code suppressDelayForForwardedBulletins}, and {@code updateType}
     * honoring Bug #7 ({@code deliveredToWatch}), per-app {@link NotificationRelaySettings.AppWatchPreferences},
     * and {@link NotificationRelayPolicy.ScreenOnMode#DELIVER_QUIETLY}.
     */
    static AlertingDecision resolveAlerting(
            boolean reconcilingSnapshot,
            boolean silentRanking,
            boolean phoneUnlockedQuiet,
            NotificationRelaySettings.AppWatchPreferences appPrefs,
            boolean onlyAlertOnce,
            boolean deliveredToWatch,
            boolean timeSensitive) {
        return resolveAlerting(
                reconcilingSnapshot,
                silentRanking,
                phoneUnlockedQuiet,
                false,
                appPrefs,
                onlyAlertOnce,
                deliveredToWatch,
                timeSensitive);
    }

    /**
     * Resolves alerting parameters including optional Android Do Not Disturb mirroring ({@code dndQuiet}).
     */
    static AlertingDecision resolveAlerting(
            boolean reconcilingSnapshot,
            boolean silentRanking,
            boolean phoneUnlockedQuiet,
            boolean dndQuiet,
            NotificationRelaySettings.AppWatchPreferences appPrefs,
            boolean onlyAlertOnce,
            boolean deliveredToWatch,
            boolean timeSensitive) {
        int updateType = deliveredToWatch
                ? BulletinDistributorCodec.UPDATE_TYPE_MODIFY
                : BulletinDistributorCodec.UPDATE_TYPE_ADD;
        NotificationRelaySettings.AppWatchPreferences safePrefs =
                appPrefs == null ? NotificationRelaySettings.AppWatchPreferences.DEFAULT : appPrefs;
        boolean mutedByOnlyAlertOnce = onlyAlertOnce && deliveredToWatch;
        boolean quiet = reconcilingSnapshot
                || silentRanking
                || dndQuiet
                || safePrefs.deliverQuietly()
                || phoneUnlockedQuiet
                || mutedByOnlyAlertOnce;
        if (quiet) {
            return new AlertingDecision(
                    false,
                    false,
                    false,
                    BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE,
                    false,
                    updateType);
        }
        int level = timeSensitive
                ? BulletinDistributorCodec.INTERRUPTION_LEVEL_TIME_SENSITIVE
                : BulletinDistributorCodec.INTERRUPTION_LEVEL_ACTIVE;
        return new AlertingDecision(
                true,
                safePrefs.soundEnabled(),
                true,
                level,
                true,
                updateType);
    }

    /** Image-only revision of an already delivered bulletin stays quiet and modifies in place. */
    static AlertingDecision resolveImageUpdateAlerting(
            boolean mediaOnlyUpdate,
            boolean deliveredToWatch,
            AlertingDecision fallback) {
        if (mediaOnlyUpdate && deliveredToWatch) {
            return new AlertingDecision(
                    false,
                    false,
                    false,
                    BulletinDistributorCodec.INTERRUPTION_LEVEL_PASSIVE,
                    false,
                    BulletinDistributorCodec.UPDATE_TYPE_MODIFY);
        }
        return fallback;
    }

    /** Active notification summary/child metadata for Bug #17 group-summary gating. */
    record GroupNotificationEntry(String androidKey, String packageName, String groupKey, boolean summary) { }

    /**
     * Tracks active notifications by {@code (packageName, groupKey)} so {@code FLAG_GROUP_SUMMARY}
     * is suppressed ONLY when at least one non-summary sibling exists for the same group.
     */
    static final class GroupChildTracker {
        private record GroupId(String packageName, String groupKey) { }
        private record Tracked(GroupId groupId, boolean summary) { }

        private final LinkedHashMap<String, Tracked> byKey = new LinkedHashMap<>(32, 0.75f, true);
        private final Map<GroupId, Set<String>> nonSummaryByGroup = new HashMap<>();
        private final Map<GroupId, Set<String>> summaryByGroup = new HashMap<>();

        void record(String androidKey, String packageName, String groupKey, boolean summary) {
            if (androidKey == null || androidKey.isBlank()) {
                return;
            }
            remove(androidKey);
            if (packageName == null || packageName.isBlank() || groupKey == null || groupKey.isBlank()) {
                return;
            }
            if (byKey.size() >= GROUP_TRACKER_MAX_ENTRIES) {
                String eldest = byKey.keySet().iterator().next();
                remove(eldest);
            }
            GroupId groupId = new GroupId(packageName, groupKey);
            byKey.put(androidKey, new Tracked(groupId, summary));
            Map<GroupId, Set<String>> target = summary ? summaryByGroup : nonSummaryByGroup;
            target.computeIfAbsent(groupId, ignored -> new LinkedHashSet<>()).add(androidKey);
        }

        void remove(String androidKey) {
            if (androidKey == null) {
                return;
            }
            Tracked prev = byKey.remove(androidKey);
            if (prev == null) {
                return;
            }
            Map<GroupId, Set<String>> target = prev.summary ? summaryByGroup : nonSummaryByGroup;
            Set<String> keys = target.get(prev.groupId);
            if (keys != null) {
                keys.remove(androidKey);
                if (keys.isEmpty()) {
                    target.remove(prev.groupId);
                }
            }
        }

        void resetFromSnapshot(Collection<GroupNotificationEntry> entries) {
            clear();
            if (entries == null) {
                return;
            }
            for (GroupNotificationEntry entry : entries) {
                if (entry != null) {
                    record(entry.androidKey(), entry.packageName(), entry.groupKey(), entry.summary());
                }
            }
        }

        boolean hasNonSummaryChild(String packageName, String groupKey, String excludeKey) {
            if (packageName == null || packageName.isBlank() || groupKey == null || groupKey.isBlank()) {
                return false;
            }
            Set<String> children = nonSummaryByGroup.get(new GroupId(packageName, groupKey));
            if (children == null || children.isEmpty()) {
                return false;
            }
            for (String childKey : children) {
                if (!childKey.equals(excludeKey)) {
                    return true;
                }
            }
            return false;
        }

        List<String> activeSummariesForGroup(String packageName, String groupKey) {
            if (packageName == null || packageName.isBlank() || groupKey == null || groupKey.isBlank()) {
                return List.of();
            }
            Set<String> summaries = summaryByGroup.get(new GroupId(packageName, groupKey));
            return (summaries == null || summaries.isEmpty()) ? List.of() : List.copyOf(summaries);
        }

        void clear() {
            byKey.clear();
            nonSummaryByGroup.clear();
            summaryByGroup.clear();
        }

        int size() {
            return byKey.size();
        }
    }

    /**
     * Bounded TTL suppressor (Bug #18) preventing Watch-initiated dismiss/snooze/remove from
     * echoing a redundant {@code REMOVE_BULLETIN} back to the Watch.
     */
    static final class WatchDismissEchoSuppressor {
        private record Entry(String publisherId, long expiresAtMs) { }

        private final long ttlMs;
        private final int maxEntries;
        private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

        WatchDismissEchoSuppressor() {
            this(WATCH_DISMISS_ECHO_TTL_MS, WATCH_DISMISS_ECHO_MAX_ENTRIES);
        }

        WatchDismissEchoSuppressor(long ttlMs, int maxEntries) {
            this.ttlMs = ttlMs;
            this.maxEntries = maxEntries;
        }

        void record(String androidKey, String publisherId, long nowMs) {
            if (androidKey == null || androidKey.isBlank() || publisherId == null || publisherId.isBlank()) {
                return;
            }
            pruneExpired(nowMs);
            entries.put(androidKey, new Entry(publisherId, nowMs + ttlMs));
            while (entries.size() > maxEntries) {
                String eldest = entries.keySet().iterator().next();
                entries.remove(eldest);
            }
        }

        boolean isSuppressed(String androidKey, String activePublisherId, long nowMs) {
            if (androidKey == null) {
                return false;
            }
            pruneExpired(nowMs);
            Entry entry = entries.get(androidKey);
            if (entry == null) {
                return false;
            }
            return activePublisherId == null || entry.publisherId.equals(activePublisherId);
        }

        boolean consumeIfSuppressed(String androidKey, String activePublisherId, long nowMs) {
            if (!isSuppressed(androidKey, activePublisherId, nowMs)) {
                return false;
            }
            entries.remove(androidKey);
            return true;
        }

        void clearKey(String androidKey) {
            if (androidKey != null) {
                entries.remove(androidKey);
            }
        }

        void clear() {
            entries.clear();
        }

        int size() {
            return entries.size();
        }

        private void pruneExpired(long nowMs) {
            Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                if (nowMs > it.next().getValue().expiresAtMs) {
                    it.remove();
                }
            }
        }
    }

    /**
     * Bounded in-memory LRU tracker of notifications intentionally skipped while the phone was
     * unlocked under {@link NotificationRelayPolicy.ScreenOnMode#SKIP} (Bug #11), preventing
     * {@code reconcileSnapshot()} from flooding Watch on reconnect or settings changes.
     */
    static final class ScreenOnSuppressedTracker {
        private final int maxEntries;
        private final LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>(32, 0.75f, true);

        ScreenOnSuppressedTracker() {
            this(SCREEN_ON_SUPPRESSED_MAX_ENTRIES);
        }

        ScreenOnSuppressedTracker(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        void record(String androidKey, byte[] baseFingerprint) {
            if (androidKey == null || androidKey.isBlank() || baseFingerprint == null) {
                return;
            }
            byte[] prev = entries.put(androidKey, baseFingerprint.clone());
            if (prev != null) {
                Arrays.fill(prev, (byte) 0);
            }
            while (entries.size() > maxEntries) {
                Iterator<Map.Entry<String, byte[]>> it = entries.entrySet().iterator();
                byte[] evicted = it.next().getValue();
                it.remove();
                Arrays.fill(evicted, (byte) 0);
            }
        }

        boolean isSuppressed(String androidKey, byte[] baseFingerprint) {
            if (androidKey == null || baseFingerprint == null) {
                return false;
            }
            byte[] stored = entries.get(androidKey);
            return stored != null && Arrays.equals(stored, baseFingerprint);
        }

        void remove(String androidKey) {
            if (androidKey == null) {
                return;
            }
            byte[] removed = entries.remove(androidKey);
            if (removed != null) {
                Arrays.fill(removed, (byte) 0);
            }
        }

        void retainKeys(Set<String> activeKeys) {
            Iterator<Map.Entry<String, byte[]>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, byte[]> entry = it.next();
                if (activeKeys == null || !activeKeys.contains(entry.getKey())) {
                    Arrays.fill(entry.getValue(), (byte) 0);
                    it.remove();
                }
            }
        }

        void clear() {
            for (byte[] fp : entries.values()) {
                Arrays.fill(fp, (byte) 0);
            }
            entries.clear();
        }

        int size() {
            return entries.size();
        }
    }

    /**
     * Aligned per-epoch retry scheduler (Bug #13):
     * <ul>
     *   <li>Exactly {@link #MAX_ATTEMPTS_PER_EPOCH} (4) attempts per epoch; after the 4th failure
     *       marks exhausted ({@code nextAttemptMs = Long.MAX_VALUE}) and never schedules a useless
     *       30s wakeup timer.</li>
     *   <li>Computes the earliest retry wakeup across ALL retryable pending revisions so an early
     *       loop exit never clobbers an earlier 2s retry with a later 15s timer.</li>
     * </ul>
     */
    static final class RetryScheduler {
        record RetryState(int attempts, long nextAttemptMs) { }

        private final Map<UUID, RetryState> retries = new HashMap<>();

        boolean isExhausted(UUID revision) {
            RetryState state = retries.get(revision);
            return state != null && state.attempts >= MAX_ATTEMPTS_PER_EPOCH;
        }

        int attempts(UUID revision) {
            RetryState state = retries.get(revision);
            return state == null ? 0 : state.attempts;
        }

        /** Returns {@code 0} if due now, {@code > 0} if waiting, or {@link Long#MAX_VALUE} if exhausted. */
        long remainingDelayMs(UUID revision, long nowMs) {
            RetryState state = retries.get(revision);
            if (state == null) {
                return 0L;
            }
            if (state.attempts >= MAX_ATTEMPTS_PER_EPOCH || state.nextAttemptMs == Long.MAX_VALUE) {
                return Long.MAX_VALUE;
            }
            long remaining = state.nextAttemptMs - nowMs;
            return remaining > 0L ? remaining : 0L;
        }

        int recordFailure(UUID revision, long nowMs) {
            RetryState prev = retries.get(revision);
            int nextAttempts = (prev == null ? 0 : prev.attempts) + 1;
            if (nextAttempts >= MAX_ATTEMPTS_PER_EPOCH) {
                retries.put(revision, new RetryState(nextAttempts, Long.MAX_VALUE));
                return nextAttempts;
            }
            long delay = RETRY_BACKOFF_MS[Math.min(nextAttempts - 1, RETRY_BACKOFF_MS.length - 1)];
            retries.put(revision, new RetryState(nextAttempts, nowMs + delay));
            return nextAttempts;
        }

        long earliestWakeupMs(Collection<UUID> pendingRevisions, Set<UUID> excludedRevisions, long nowMs) {
            long earliest = Long.MAX_VALUE;
            if (pendingRevisions == null) {
                return earliest;
            }
            for (UUID revision : pendingRevisions) {
                if (excludedRevisions != null && excludedRevisions.contains(revision)) {
                    continue;
                }
                RetryState state = retries.get(revision);
                if (state == null || state.attempts >= MAX_ATTEMPTS_PER_EPOCH
                        || state.nextAttemptMs == Long.MAX_VALUE) {
                    continue;
                }
                long delay = state.nextAttemptMs - nowMs;
                if (delay <= 0L) {
                    continue;
                }
                if (delay < earliest) {
                    earliest = delay;
                }
            }
            return earliest;
        }

        void remove(UUID revision) {
            retries.remove(revision);
        }

        void retainAll(Set<UUID> validRevisions) {
            retries.keySet().retainAll(validRevisions);
        }

        void clear() {
            retries.clear();
        }
    }

    /** Cache key for bounded extracted notification images/avatars (Bug #21). */
    record MediaCacheKey(String androidKey, long postTimeMs, String descriptor) { }

    /**
     * Thread-safe bounded LRU media cache distinguishing cache miss from cached empty/absent results
     * and wiping byte buffers on eviction/clear.
     */
    static final class MediaCache {
        record Lookup(boolean hit, byte[] bytes) {
            static final Lookup MISS = new Lookup(false, null);
        }

        private static final byte[] EMPTY_SENTINEL = new byte[0];

        private final int maxEntries;
        private final int maxTotalBytes;
        private final LinkedHashMap<MediaCacheKey, byte[]> entries = new LinkedHashMap<>(32, 0.75f, true);
        private int totalBytes;

        MediaCache() {
            this(MEDIA_CACHE_MAX_ENTRIES, MEDIA_CACHE_MAX_TOTAL_BYTES);
        }

        MediaCache(int maxEntries, int maxTotalBytes) {
            this.maxEntries = maxEntries;
            this.maxTotalBytes = maxTotalBytes;
        }

        synchronized Lookup get(MediaCacheKey key) {
            if (key == null) {
                return Lookup.MISS;
            }
            byte[] stored = entries.get(key);
            if (stored == null) {
                return Lookup.MISS;
            }
            if (stored == EMPTY_SENTINEL) {
                return new Lookup(true, null);
            }
            return new Lookup(true, stored.clone());
        }

        synchronized void put(MediaCacheKey key, byte[] bytes) {
            if (key == null) {
                return;
            }
            if (bytes != null && bytes.length > maxTotalBytes) {
                return;
            }
            byte[] prev = entries.remove(key);
            if (prev != null && prev != EMPTY_SENTINEL) {
                totalBytes -= prev.length;
                Arrays.fill(prev, (byte) 0);
            }
            byte[] stored = (bytes == null || bytes.length == 0) ? EMPTY_SENTINEL : bytes.clone();
            entries.put(key, stored);
            if (stored != EMPTY_SENTINEL) {
                totalBytes += stored.length;
            }
            while (entries.size() > maxEntries || totalBytes > maxTotalBytes) {
                Iterator<Map.Entry<MediaCacheKey, byte[]>> it = entries.entrySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                byte[] evicted = it.next().getValue();
                it.remove();
                if (evicted != EMPTY_SENTINEL) {
                    totalBytes -= evicted.length;
                    Arrays.fill(evicted, (byte) 0);
                }
            }
        }

        synchronized void clear() {
            for (byte[] value : entries.values()) {
                if (value != EMPTY_SENTINEL) {
                    Arrays.fill(value, (byte) 0);
                }
            }
            entries.clear();
            totalBytes = 0;
        }

        synchronized int size() {
            return entries.size();
        }

        synchronized int totalBytes() {
            return totalBytes;
        }
    }

    /**
     * Thread-safe latest-wins generation guard ensuring stale async image/avatar completions
     * never overwrite newer updates, removed notifications, or post-unpair state (Bug #21).
     */
    static final class KeyGenerationTracker {
        private final int maxEntries;
        private final LinkedHashMap<String, Long> generations = new LinkedHashMap<>(32, 0.75f, true);
        private long counter;

        KeyGenerationTracker() {
            this(GENERATION_MAX_ENTRIES);
        }

        KeyGenerationTracker(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        synchronized long nextGeneration(String androidKey) {
            if (androidKey == null || androidKey.isBlank()) {
                return 0L;
            }
            long gen = ++counter;
            generations.put(androidKey, gen);
            while (generations.size() > maxEntries) {
                String eldest = generations.keySet().iterator().next();
                generations.remove(eldest);
            }
            return gen;
        }

        synchronized boolean isCurrent(String androidKey, long generation) {
            if (androidKey == null || generation <= 0L) {
                return false;
            }
            Long current = generations.get(androidKey);
            return current != null && current == generation;
        }

        synchronized void invalidate(String androidKey) {
            if (androidKey != null) {
                generations.remove(androidKey);
            }
        }

        synchronized void invalidateAll() {
            generations.clear();
            counter++;
        }
    }

    /**
     * Invalidates in-flight async media generations for every tracked group summary in
     * {@code (packageName, groupKey)} other than {@code arrivingKey} unconditionally, so an
     * in-flight summary extraction can never commit after a non-summary sibling child arrives.
     */
    static List<String> invalidateSummariesForGroup(
            GroupChildTracker groupChildTracker,
            KeyGenerationTracker mediaGenerations,
            String packageName,
            String groupKey,
            String arrivingKey) {
        if (groupChildTracker == null) {
            return List.of();
        }
        List<String> summaries = groupChildTracker.activeSummariesForGroup(packageName, groupKey);
        if (summaries.isEmpty()) {
            return List.of();
        }
        List<String> retired = new ArrayList<>();
        for (String summaryKey : summaries) {
            if (!summaryKey.equals(arrivingKey)) {
                if (mediaGenerations != null) {
                    mediaGenerations.invalidate(summaryKey);
                }
                retired.add(summaryKey);
            }
        }
        return retired;
    }

    /** Post-commit projection result for {@code reconcileSnapshot()} (Bugs #14, #16, #18). */
    record ReconcilePostCommitResult<S>(
            Map<String, S> activeBulletins,
            Map<String, byte[]> activeBaseFingerprints,
            Map<String, byte[]> activeMediaBaseFingerprints,
            Map<String, String> activeImageDescriptors,
            Map<String, Long> activeImageContentHashes,
            Set<String> watchDismissKeysToClear) { }

    /**
     * Projects post-commit {@code activeBulletins}, {@code activeBaseFingerprints},
     * {@code activeMediaBaseFingerprints}, {@code activeImageDescriptors},
     * {@code activeImageContentHashes}, and {@code watchDismissSuppressor} clearances strictly
     * from the actual post-commit active queue keys so a failed {@code commit()} never inserts
     * an uncommitted key or poisons any active-state map with an uncommitted revision.
     */
    static <S> ReconcilePostCommitResult<S> resolveReconcilePostCommit(
            Set<String> postCommitActiveQueueKeys,
            boolean committed,
            Set<String> upsertedKeys,
            Set<String> unchangedKeys,
            Set<String> preservedFailedMediaKeys,
            Collection<String> consumedWatchDismissKeys,
            Map<String, S> previousActive,
            Map<String, byte[]> previousBaseFingerprints,
            Map<String, byte[]> previousMediaBaseFingerprints,
            Map<String, String> previousImageDescriptors,
            Map<String, Long> previousImageContentHashes,
            Map<String, S> preservedSnapshotActive,
            Map<String, S> candidateActive,
            Map<String, byte[]> candidateBaseFingerprints,
            Map<String, byte[]> candidateMediaBaseFingerprints,
            Map<String, String> candidateImageDescriptors,
            Map<String, Long> candidateImageContentHashes) {
        Map<String, S> nextActive = new HashMap<>();
        Map<String, byte[]> nextBaseFingerprints = new HashMap<>();
        Map<String, byte[]> nextMediaBaseFingerprints = new HashMap<>();
        Map<String, String> nextImageDescriptors = new HashMap<>();
        Map<String, Long> nextImageContentHashes = new HashMap<>();
        Set<String> activeKeys = postCommitActiveQueueKeys == null ? Set.of() : postCommitActiveQueueKeys;

        for (String key : activeKeys) {
            boolean unchanged = unchangedKeys != null && unchangedKeys.contains(key);
            boolean changedAndCommitted = committed && upsertedKeys != null && upsertedKeys.contains(key);
            boolean promoteCandidate = changedAndCommitted || unchanged;
            if (promoteCandidate) {
                S promotedSbn = candidateActive == null ? null : candidateActive.get(key);
                if (promotedSbn != null) {
                    nextActive.put(key, promotedSbn);
                } else if (previousActive != null && previousActive.containsKey(key)) {
                    nextActive.put(key, previousActive.get(key));
                }
                byte[] promotedFp = candidateBaseFingerprints == null ? null : candidateBaseFingerprints.get(key);
                if (promotedFp != null) {
                    nextBaseFingerprints.put(key, promotedFp.clone());
                } else if (previousBaseFingerprints != null && previousBaseFingerprints.get(key) != null) {
                    nextBaseFingerprints.put(key, previousBaseFingerprints.get(key).clone());
                }
                byte[] promotedMediaFp = candidateMediaBaseFingerprints == null
                        ? null : candidateMediaBaseFingerprints.get(key);
                if (promotedMediaFp != null) {
                    nextMediaBaseFingerprints.put(key, promotedMediaFp.clone());
                } else if (previousMediaBaseFingerprints != null
                        && previousMediaBaseFingerprints.get(key) != null) {
                    nextMediaBaseFingerprints.put(key, previousMediaBaseFingerprints.get(key).clone());
                }
                if (candidateImageDescriptors != null && candidateImageDescriptors.containsKey(key)) {
                    String descriptor = candidateImageDescriptors.get(key);
                    if (descriptor != null) {
                        nextImageDescriptors.put(key, descriptor);
                    }
                } else if (previousImageDescriptors != null
                        && previousImageDescriptors.get(key) != null) {
                    nextImageDescriptors.put(key, previousImageDescriptors.get(key));
                }
                if (candidateImageContentHashes != null && candidateImageContentHashes.containsKey(key)) {
                    Long hash = candidateImageContentHashes.get(key);
                    if (hash != null) {
                        nextImageContentHashes.put(key, hash);
                    }
                } else if (previousImageContentHashes != null
                        && previousImageContentHashes.get(key) != null) {
                    nextImageContentHashes.put(key, previousImageContentHashes.get(key));
                }
            } else if (preservedFailedMediaKeys != null && preservedFailedMediaKeys.contains(key)) {
                S promotedSbn = candidateActive == null ? null : candidateActive.get(key);
                if (promotedSbn != null) {
                    nextActive.put(key, promotedSbn);
                } else if (previousActive != null && previousActive.containsKey(key)) {
                    nextActive.put(key, previousActive.get(key));
                }
                byte[] promotedFp = candidateBaseFingerprints == null ? null : candidateBaseFingerprints.get(key);
                if (promotedFp != null) {
                    nextBaseFingerprints.put(key, promotedFp.clone());
                } else if (previousBaseFingerprints != null && previousBaseFingerprints.get(key) != null) {
                    nextBaseFingerprints.put(key, previousBaseFingerprints.get(key).clone());
                }
                byte[] promotedMediaFp = candidateMediaBaseFingerprints == null
                        ? null : candidateMediaBaseFingerprints.get(key);
                if (promotedMediaFp != null) {
                    nextMediaBaseFingerprints.put(key, promotedMediaFp.clone());
                } else if (previousMediaBaseFingerprints != null
                        && previousMediaBaseFingerprints.get(key) != null) {
                    nextMediaBaseFingerprints.put(key, previousMediaBaseFingerprints.get(key).clone());
                }
                String promotedDescriptor = candidateImageDescriptors == null
                        ? null : candidateImageDescriptors.get(key);
                if (promotedDescriptor != null) {
                    nextImageDescriptors.put(key, promotedDescriptor);
                } else if (previousImageDescriptors != null
                        && previousImageDescriptors.get(key) != null) {
                    nextImageDescriptors.put(key, previousImageDescriptors.get(key));
                }
                if (previousImageContentHashes != null
                        && previousImageContentHashes.get(key) != null) {
                    nextImageContentHashes.put(key, previousImageContentHashes.get(key));
                }
            } else {
                S keptSbn = preservedSnapshotActive == null ? null : preservedSnapshotActive.get(key);
                if (keptSbn != null) {
                    nextActive.put(key, keptSbn);
                } else if (previousActive != null && previousActive.containsKey(key)) {
                    nextActive.put(key, previousActive.get(key));
                }
                byte[] prevFp = previousBaseFingerprints == null ? null : previousBaseFingerprints.get(key);
                if (prevFp != null) {
                    nextBaseFingerprints.put(key, prevFp.clone());
                }
                byte[] prevMediaFp = previousMediaBaseFingerprints == null
                        ? null : previousMediaBaseFingerprints.get(key);
                if (prevMediaFp != null) {
                    nextMediaBaseFingerprints.put(key, prevMediaFp.clone());
                }
                if (previousImageDescriptors != null
                        && previousImageDescriptors.get(key) != null) {
                    nextImageDescriptors.put(key, previousImageDescriptors.get(key));
                }
                if (previousImageContentHashes != null
                        && previousImageContentHashes.get(key) != null) {
                    nextImageContentHashes.put(key, previousImageContentHashes.get(key));
                }
            }
        }

        Set<String> dismissKeysToClear = new LinkedHashSet<>();
        if (committed) {
            if (consumedWatchDismissKeys != null) {
                dismissKeysToClear.addAll(consumedWatchDismissKeys);
            }
            if (upsertedKeys != null) {
                dismissKeysToClear.addAll(upsertedKeys);
            }
        }
        return new ReconcilePostCommitResult<>(
                nextActive,
                nextBaseFingerprints,
                nextMediaBaseFingerprints,
                nextImageDescriptors,
                nextImageContentHashes,
                dismissKeysToClear);
    }
}
