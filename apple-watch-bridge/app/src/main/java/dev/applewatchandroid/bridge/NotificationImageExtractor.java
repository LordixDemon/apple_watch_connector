package dev.applewatchandroid.bridge;

import android.app.Notification;
import android.app.Person;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts bounded notification attachment images and subordinate contact/sender avatars strictly
 * from media already exposed by the Android notification (never fetches remote URLs).
 */
final class NotificationImageExtractor {
    static final int MAX_EDGE = 512;
    static final int MAX_BYTES = BulletinDistributorCodec.MAX_IMAGE_BYTES;
    private static final int MAX_AVATAR_BYTES = NotificationRelayHelpers.MAX_AVATAR_PNG_BYTES;
    private static final int[] AVATAR_STEP_SIZES = {66, 58, 48, 36, 24};
    private static final long CONTENT_TIMEOUT_MS = 1_500L;
    private static final long AVATAR_TIMEOUT_MS = 500L;
    private static final int MAX_CONTENT_READ_BYTES = 8 * 1024 * 1024;
    private static final int MAX_BITMAP_EDGE_LIMIT = 32_768;

    private static final Pattern ICON_BITMAP_SIZE = Pattern.compile("size=(\\d+)x(\\d+)");

    private static final ExecutorService CONTENT_IO = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "watch-notif-image-io");
        thread.setDaemon(true);
        return thread;
    });

    private NotificationImageExtractor() {
    }

    record Extraction(
            byte[] bytes,
            NotificationRelayHelpers.ImageSourceKind source,
            NotificationRelayHelpers.ImageDropReason failureReason) {
        boolean attached() {
            return bytes != null && bytes.length > 0;
        }

        /** Returns a bounded diagnostic code, or {@code null} for benign ineligible sources. */
        String diagnosticCode() {
            if (attached()) {
                return NotificationRelayHelpers.imageAttachedCode(source, bytes);
            }
            NotificationRelayHelpers.ImageDropReason reason = failureReason == null
                    ? NotificationRelayHelpers.ImageDropReason.FAILED : failureReason;
            return reason.reportable
                    ? NotificationRelayHelpers.imageDroppedCode(source, reason) : null;
        }

        static Extraction attached(byte[] bytes, NotificationRelayHelpers.ImageSourceKind source) {
            return new Extraction(bytes, source, null);
        }

        static Extraction dropped(
                NotificationRelayHelpers.ImageSourceKind source,
                NotificationRelayHelpers.ImageDropReason reason) {
            return new Extraction(null, source, reason);
        }
    }

    private record ImageSource(NotificationRelayHelpers.ImageSourceKind kind, String descriptor) { }

    /**
     * Returns a stable, strictly non-decoding descriptor for the notification's body/attachment
     * image source, or {@code null} when no attachment image source is present. This method is
     * called on the single-threaded notification I/O executor and never invokes
     * {@link Icon#loadDrawable(Context)} or bitmap decoding.
     */
    static String describeImageSource(Notification notification) {
        ImageSource source = imageSource(notification);
        return source == null ? null : source.descriptor;
    }

    /** Retained overload for instrumentation probes; {@code context} is intentionally unused. */
    static String describeImageSource(Context context, Notification notification) {
        return describeImageSource(notification);
    }

    private static ImageSource imageSource(Notification notification) {
        if (notification == null || notification.extras == null) {
            return null;
        }
        try {
            Bitmap picture = notification.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            if (isValidBitmap(picture)) {
                return new ImageSource(
                        NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP,
                        NotificationRelayHelpers.IMAGE_SOURCE_PICTURE_BITMAP + bitmapSignature(picture));
            }
            Icon icon = notification.extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
            if (icon != null) {
                String signature = iconSignature(icon);
                if (signature != null) {
                    return new ImageSource(
                            NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                            NotificationRelayHelpers.IMAGE_SOURCE_PICTURE_ICON + signature);
                }
            }
            Uri latestUri = latestMessagingImageUri(notification.extras);
            if (latestUri != null) {
                return new ImageSource(
                        NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                        NotificationRelayHelpers.IMAGE_SOURCE_MESSAGING_URI + latestUri);
            }
            if (!isCommunicationNotification(notification)) {
                Icon largeIcon = notification.getLargeIcon();
                if (largeIcon != null && largeIcon.getType() != Icon.TYPE_RESOURCE
                        && largeIcon.getType() != Icon.TYPE_ADAPTIVE_BITMAP) {
                    String signature = iconSignature(largeIcon);
                    if (signature != null && largeIconMetadataEligible(largeIcon, signature)) {
                        return new ImageSource(
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                NotificationRelayHelpers.IMAGE_SOURCE_LARGE_ICON + signature);
                    }
                }
            }
        } catch (RuntimeException | OutOfMemoryError ignored) {
        }
        return null;
    }

    /**
     * Returns a stable descriptor for the notification's sender/contact avatar source, or
     * {@code null} when no contact avatar source is present.
     */
    static String describeAvatarSource(Notification notification, WatchSectionIconProfile profile) {
        if (notification == null || profile == null) {
            return null;
        }
        try {
            Icon avatarIcon = selectAvatarIcon(notification);
            if (avatarIcon == null) {
                return null;
            }
            if (avatarIcon.getType() == Icon.TYPE_URI || avatarIcon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
                Uri uri = avatarIcon.getUri();
                if (uri == null || !"content".equals(uri.getScheme())) {
                    return null;
                }
                return "avatar:" + profile.profileId() + ":uri:" + uri;
            }
            return "avatar:" + profile.profileId() + ":icon:" + avatarIcon.getType()
                    + ":" + System.identityHashCode(avatarIcon);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static byte[] extract(Context context, Notification notification) {
        return extractResult(context, notification).bytes();
    }

    static Extraction extractResult(Context context, Notification notification) {
        if (context == null || notification == null || notification.extras == null) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.NONE,
                    NotificationRelayHelpers.ImageDropReason.NO_SOURCE);
        }
        try {
            Bitmap picture = notification.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            if (isValidBitmap(picture)) {
                byte[] bytes = encode(picture);
                return bytes == null
                        ? Extraction.dropped(
                                NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP,
                                NotificationRelayHelpers.ImageDropReason.ENCODE_FAILED)
                        : Extraction.attached(
                                bytes, NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP);
            }
            Icon icon = notification.extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
            if (icon != null) {
                byte[] bytes = extractIconBytes(context, icon);
                if (bytes != null) {
                    return Extraction.attached(
                            bytes, NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON);
                }
                return Extraction.dropped(
                        NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                        iconFailureReason(icon));
            }
            // Bug #4: inspect ONLY the latest message in MessagingStyle; never attach stale older photos.
            Uri latestUri = latestMessagingImageUri(notification.extras);
            if (latestUri != null) {
                Bitmap decoded = contentBitmap(context, latestUri, MAX_EDGE, CONTENT_TIMEOUT_MS);
                if (decoded == null || !isValidBitmap(decoded)) {
                    if (decoded != null) decoded.recycle();
                    return Extraction.dropped(
                            NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                            NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
                }
                try {
                    byte[] bytes = encode(decoded);
                    return bytes == null
                            ? Extraction.dropped(
                                    NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                                    NotificationRelayHelpers.ImageDropReason.ENCODE_FAILED)
                            : Extraction.attached(
                                    bytes, NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI);
                } finally {
                    decoded.recycle();
                }
            }
            if (!isCommunicationNotification(notification)) {
                Icon largeIcon = notification.getLargeIcon();
                if (largeIcon != null) {
                    return extractLargeIcon(context, largeIcon);
                }
            }
        } catch (Exception | OutOfMemoryError unavailable) {
            // Missing URI grants or malformed media must not suppress notification text.
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.NONE,
                    NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
        }
        return Extraction.dropped(
                NotificationRelayHelpers.ImageSourceKind.NONE,
                NotificationRelayHelpers.ImageDropReason.NO_SOURCE);
    }

    private static byte[] extractIconBytes(Context context, Icon icon) {
        int type = icon.getType();
        if (type == Icon.TYPE_URI || type == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            return contentImage(context, icon.getUri());
        }
        if (type == Icon.TYPE_DATA) {
            Bitmap decoded = decodeIconData(icon, MAX_EDGE);
            if (decoded == null) {
                return null;
            }
            try {
                return encode(decoded);
            } finally {
                decoded.recycle();
            }
        }
        Drawable drawable = loadDrawableSafely(context, icon);
        return drawable == null ? null : encodeDrawable(drawable);
    }

    private static Drawable loadDrawableSafely(Context context, Icon icon) {
        if (context == null || icon == null) {
            return null;
        }
        try {
            return icon.loadDrawable(context);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    private static NotificationRelayHelpers.ImageDropReason iconFailureReason(Icon icon) {
        if (icon != null
                && (icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP)) {
            Uri uri = icon.getUri();
            return uri == null || !"content".equals(uri.getScheme())
                    ? NotificationRelayHelpers.ImageDropReason.UNSUPPORTED_URI
                    : NotificationRelayHelpers.ImageDropReason.DECODE_FAILED;
        }
        return NotificationRelayHelpers.ImageDropReason.DECODE_FAILED;
    }

    private static Extraction extractLargeIcon(Context context, Icon icon) {
        int type = icon.getType();
        if (type == Icon.TYPE_RESOURCE || type == Icon.TYPE_ADAPTIVE_BITMAP) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    NotificationRelayHelpers.ImageDropReason.INELIGIBLE);
        }
        if (type == Icon.TYPE_URI || type == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            Uri uri = icon.getUri();
            if (uri == null || !"content".equals(uri.getScheme())) {
                return Extraction.dropped(
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        NotificationRelayHelpers.ImageDropReason.UNSUPPORTED_URI);
            }
            Bitmap decoded = contentBitmap(context, uri, MAX_EDGE, CONTENT_TIMEOUT_MS);
            if (decoded == null) {
                return Extraction.dropped(
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
            }
            try {
                if (!NotificationRelayHelpers.isUsableLargeIconDimensions(
                        decoded.getWidth(), decoded.getHeight())) {
                    return Extraction.dropped(
                            NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                            NotificationRelayHelpers.ImageDropReason.TOO_SMALL);
                }
                byte[] bytes = encode(decoded);
                return bytes == null
                        ? Extraction.dropped(
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                NotificationRelayHelpers.ImageDropReason.ENCODE_FAILED)
                        : Extraction.attached(
                                bytes, NotificationRelayHelpers.ImageSourceKind.LARGE_ICON);
            } finally {
                decoded.recycle();
            }
        }
        if (type == Icon.TYPE_DATA) {
            Bitmap decoded = decodeIconData(icon, MAX_EDGE);
            if (decoded == null) {
                return Extraction.dropped(
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
            }
            try {
                if (!NotificationRelayHelpers.isUsableLargeIconDimensions(
                        decoded.getWidth(), decoded.getHeight())) {
                    return Extraction.dropped(
                            NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                            NotificationRelayHelpers.ImageDropReason.TOO_SMALL);
                }
                byte[] bytes = encode(decoded);
                return bytes == null
                        ? Extraction.dropped(
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                NotificationRelayHelpers.ImageDropReason.ENCODE_FAILED)
                        : Extraction.attached(
                                bytes, NotificationRelayHelpers.ImageSourceKind.LARGE_ICON);
            } finally {
                decoded.recycle();
            }
        }
        Drawable drawable = loadDrawableSafely(context, icon);
        if (drawable == null) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
        }
        int width = drawable.getIntrinsicWidth();
        int height = drawable.getIntrinsicHeight();
        if (width < 1 || height < 1) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    NotificationRelayHelpers.ImageDropReason.DECODE_FAILED);
        }
        if (Math.max(width, height) > MAX_BITMAP_EDGE_LIMIT) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    NotificationRelayHelpers.ImageDropReason.TOO_LARGE);
        }
        if (!NotificationRelayHelpers.isUsableLargeIconDimensions(width, height)) {
            return Extraction.dropped(
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    NotificationRelayHelpers.ImageDropReason.TOO_SMALL);
        }
        byte[] bytes = encodeDrawable(drawable);
        return bytes == null
                ? Extraction.dropped(
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        NotificationRelayHelpers.ImageDropReason.ENCODE_FAILED)
                : Extraction.attached(bytes, NotificationRelayHelpers.ImageSourceKind.LARGE_ICON);
    }

    private static byte[] encodeDrawable(Drawable drawable) {
        int width = Math.max(1, drawable.getIntrinsicWidth());
        int height = Math.max(1, drawable.getIntrinsicHeight());
        if (Math.max(width, height) > MAX_BITMAP_EDGE_LIMIT) {
            return null;
        }
        float scale = Math.min(1f, (float) MAX_EDGE / Math.max(width, height));
        Bitmap image = Bitmap.createBitmap(
                Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)),
                Bitmap.Config.ARGB_8888);
        try {
            drawable.setBounds(0, 0, image.getWidth(), image.getHeight());
            drawable.draw(new Canvas(image));
            return encode(image);
        } finally {
            image.recycle();
        }
    }

    private static boolean isValidBitmap(Bitmap bitmap) {
        return bitmap != null && !bitmap.isRecycled()
                && bitmap.getWidth() > 0 && bitmap.getHeight() > 0;
    }

    private static String bitmapSignature(Bitmap bitmap) {
        if (!isValidBitmap(bitmap)) {
            return "invalid";
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int hash = width * 31 + height;
        try {
            int sampleHash = hash;
            int columns = Math.min(5, width);
            int rows = Math.min(5, height);
            for (int row = 0; row < rows; row++) {
                int y = rows == 1 ? 0 : (int) ((long) row * (height - 1) / (rows - 1));
                for (int col = 0; col < columns; col++) {
                    int x = columns == 1 ? 0 : (int) ((long) col * (width - 1) / (columns - 1));
                    sampleHash = 31 * sampleHash + bitmap.getPixel(x, y);
                }
            }
            hash = sampleHash;
        } catch (RuntimeException ignored) {
            // Hardware bitmaps cannot be sampled with getPixel; bind the descriptor to the
            // immutable bitmap identity instead of degrading to dimensions only.
            hash = 31 * hash + System.identityHashCode(bitmap);
        }
        return width + "x" + height + ":" + Integer.toHexString(hash);
    }

    /**
     * Avoids dispatching ordinary app/contact badges to the media executor when TYPE_BITMAP
     * metadata already exposes photo-ineligible dimensions. Unknown formats stay eligible.
     */
    private static boolean largeIconMetadataEligible(Icon icon, String signature) {
        if (icon == null || icon.getType() != Icon.TYPE_BITMAP || signature == null) {
            return true;
        }
        Matcher match = ICON_BITMAP_SIZE.matcher(signature);
        if (!match.find()) return true;
        try {
            int width = Integer.parseInt(match.group(1));
            int height = Integer.parseInt(match.group(2));
            return NotificationRelayHelpers.isUsableLargeIconDimensions(width, height);
        } catch (NumberFormatException unavailable) {
            return true;
        }
    }

    /**
     * Purely inspects Icon metadata without calling {@link Icon#loadDrawable(Context)}.
     * Used on the single-threaded notification I/O executor.
     */
    private static String iconSignature(Icon icon) {
        if (icon == null) {
            return null;
        }
        int type = icon.getType();
        if (type == Icon.TYPE_URI || type == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            Uri uri = icon.getUri();
            return uri != null && "content".equals(uri.getScheme()) ? "uri:" + uri : null;
        }
        if (type == Icon.TYPE_RESOURCE) {
            return "res:" + icon.getResPackage() + ":" + icon.getResId();
        }
        // TYPE_BITMAP / TYPE_ADAPTIVE_BITMAP / TYPE_DATA: toString() exposes only bounded
        // metadata (e.g. size=WxH or len=N) without decoding or allocating pixels.
        if (type == Icon.TYPE_BITMAP || type == Icon.TYPE_ADAPTIVE_BITMAP || type == Icon.TYPE_DATA) {
            return icon.toString();
        }
        return "type:" + type;
    }

    private static boolean isCommunicationNotification(Notification notification) {
        if (notification == null) {
            return false;
        }
        Bundle extras = notification.extras;
        if (extras != null) {
            Parcelable[] rawMessages =
                    extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
            if (rawMessages != null && rawMessages.length > 0) {
                return true;
            }
            if (Notification.MessagingStyle.class.getName()
                    .equals(extras.getString(Notification.EXTRA_TEMPLATE))) {
                return true;
            }
            ArrayList<Person> people =
                    extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person.class);
            if (people != null && !people.isEmpty()) {
                return true;
            }
        }
        if (Notification.CATEGORY_MESSAGE.equals(notification.category)
                || Notification.CATEGORY_SOCIAL.equals(notification.category)
                || Notification.CATEGORY_EMAIL.equals(notification.category)
                || Notification.CATEGORY_CALL.equals(notification.category)) {
            return true;
        }
        String shortcut = notification.getShortcutId();
        return shortcut != null && !shortcut.isBlank();
    }

    /**
     * Best-effort extraction of a compact sender/contact avatar PNG bounded to {@value #MAX_AVATAR_BYTES}
     * bytes for {@code BLTPBBulletin.icon} (tag 51) + {@code hasSubordinateIcon = true} (tag 62).
     */
    static byte[] extractAvatarPngBytes(
            Context context,
            Notification notification,
            WatchSectionIconProfile profile) {
        if (context == null || notification == null || profile == null) {
            return null;
        }
        try {
            Icon avatarIcon = selectAvatarIcon(notification);
            if (avatarIcon == null) {
                return null;
            }
            WatchSectionIconProfile.VariantSpec targetSpec = profile.subordinateIconVariant();
            int targetSize = targetSpec.pixelSize();
            if (avatarIcon.getType() == Icon.TYPE_URI || avatarIcon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
                Bitmap decoded = contentBitmap(context, avatarIcon.getUri(), targetSize, AVATAR_TIMEOUT_MS);
                if (decoded == null) {
                    return null;
                }
                try {
                    return encodeAvatarPng(decoded, targetSize);
                } finally {
                    decoded.recycle();
                }
            }
            Drawable drawable = avatarIcon.loadDrawable(context);
            if (drawable == null) {
                return null;
            }
            int intrinsicW = drawable.getIntrinsicWidth();
            int intrinsicH = drawable.getIntrinsicHeight();
            if (Math.max(intrinsicW, intrinsicH) > MAX_BITMAP_EDGE_LIMIT) {
                return null;
            }
            Bitmap rendered = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(rendered);
                if (intrinsicW > 0 && intrinsicH > 0 && intrinsicW != intrinsicH) {
                    float scale = Math.max((float) targetSize / intrinsicW, (float) targetSize / intrinsicH);
                    int drawW = Math.max(targetSize, Math.round(intrinsicW * scale));
                    int drawH = Math.max(targetSize, Math.round(intrinsicH * scale));
                    int left = (targetSize - drawW) / 2;
                    int top = (targetSize - drawH) / 2;
                    drawable.setBounds(left, top, left + drawW, top + drawH);
                } else {
                    drawable.setBounds(0, 0, targetSize, targetSize);
                }
                drawable.draw(canvas);
                return encodeAvatarPng(rendered, targetSize);
            } finally {
                rendered.recycle();
            }
        } catch (Exception | OutOfMemoryError unavailable) {
            return null;
        }
    }

    /** Wraps an extracted avatar PNG into a Watch {@code SectionIcon} with {@code precomposed = false}. */
    static BulletinDistributorCodec.SectionIcon wrapAvatarPng(byte[] png, WatchSectionIconProfile profile) {
        if (png == null || png.length < 8 || png.length > MAX_AVATAR_BYTES || profile == null) {
            return null;
        }
        WatchSectionIconProfile.VariantSpec spec = profile.subordinateIconVariant();
        return new BulletinDistributorCodec.SectionIcon(List.of(
                new BulletinDistributorCodec.SectionIconVariant(spec.format(), png, false)));
    }

    static BulletinDistributorCodec.SectionIcon extractAvatar(
            Context context,
            Notification notification,
            WatchSectionIconProfile profile) {
        byte[] png = extractAvatarPngBytes(context, notification, profile);
        if (png == null) {
            return null;
        }
        try {
            return wrapAvatarPng(png, profile);
        } finally {
            Arrays.fill(png, (byte) 0);
        }
    }

    private static Uri latestMessagingImageUri(Bundle extras) {
        Parcelable[] rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        if (rawMessages == null || rawMessages.length == 0) {
            return null;
        }
        List<Notification.MessagingStyle.Message> messages =
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(rawMessages);
        if (messages.isEmpty()) {
            return null;
        }
        Notification.MessagingStyle.Message latest = messages.get(messages.size() - 1);
        Uri uri = latest.getDataUri();
        String mime = latest.getDataMimeType();
        if (uri == null || !"content".equals(uri.getScheme()) || mime == null
                || !mime.regionMatches(true, 0, "image/", 0, 6)) {
            return null;
        }
        return uri;
    }

    private static Icon selectAvatarIcon(Notification notification) {
        Bundle extras = notification.extras;
        if (extras != null) {
            Parcelable[] rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
            if (rawMessages != null && rawMessages.length > 0) {
                List<Notification.MessagingStyle.Message> messages =
                        Notification.MessagingStyle.Message.getMessagesFromBundleArray(rawMessages);
                if (!messages.isEmpty()) {
                    Person sender = messages.get(messages.size() - 1).getSenderPerson();
                    if (sender != null && sender.getIcon() != null) {
                        return sender.getIcon();
                    }
                }
            }
            ArrayList<Person> people = extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person.class);
            if (people != null) {
                for (Person person : people) {
                    if (person != null && person.getIcon() != null) {
                        return person.getIcon();
                    }
                }
            }
        }
        return isCommunicationNotification(notification) ? notification.getLargeIcon() : null;
    }

    private static boolean isSelfProvider(Context context, Uri uri) {
        String authority = uri.getAuthority();
        if (authority == null || authority.isEmpty()) {
            return true;
        }
        try {
            ProviderInfo provider = context.getPackageManager().resolveContentProvider(authority, 0);
            if (provider != null && context.getPackageName().equals(provider.packageName)) {
                return true;
            }
        } catch (RuntimeException ignored) {
        }
        return authority.equals(context.getPackageName());
    }

    private static byte[] contentImage(Context context, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || isSelfProvider(context, uri)) {
            return null;
        }
        Future<byte[]> task = CONTENT_IO.submit(() -> readContentImage(context, uri));
        try {
            return task.get(CONTENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            return null;
        } catch (Exception timedOutOrFailed) {
            task.cancel(true);
            return null;
        }
    }

    private static Bitmap contentBitmap(Context context, Uri uri, int maxEdge, long timeoutMs) {
        if (uri == null || !"content".equals(uri.getScheme()) || isSelfProvider(context, uri)) {
            return null;
        }
        Future<Bitmap> task = CONTENT_IO.submit(() -> decodeContentBitmap(context, uri, maxEdge));
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            task.cancel(true);
            return null;
        } catch (Exception timedOutOrFailed) {
            task.cancel(true);
            return null;
        }
    }

    private static byte[] readContentImage(Context context, Uri uri) {
        Bitmap image = decodeContentBitmap(context, uri, MAX_EDGE);
        if (image == null) {
            return null;
        }
        try {
            return encode(image);
        } finally {
            image.recycle();
        }
    }

    private static Bitmap decodeContentBitmap(Context context, Uri uri, int maxEdge) {
        try (var input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                return null;
            }
            byte[] bytes = input.readNBytes(MAX_CONTENT_READ_BYTES + 1);
            try {
                if (bytes.length > MAX_CONTENT_READ_BYTES) {
                    return null;
                }
                return decodeBoundedBitmap(bytes, maxEdge);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (Exception | OutOfMemoryError unavailable) {
            // Revoked or unreadable content URIs must not suppress notification text.
            return null;
        }
    }

    /**
     * Decodes an {@code Icon.TYPE_DATA} payload with explicit bounds instead of calling
     * {@link Icon#loadDrawable(Context)}, which decodes the entire compressed image unbounded.
     * Extracted only on the media executor.
     */
    private static Bitmap decodeIconData(Icon icon, int maxEdge) {
        if (icon == null || icon.getType() != Icon.TYPE_DATA) {
            return null;
        }
        Parcel parcel = Parcel.obtain();
        try {
            icon.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            int type = parcel.readInt();
            if (type != Icon.TYPE_DATA) {
                return null;
            }
            int declaredLength = parcel.readInt();
            if (declaredLength <= 0 || declaredLength > MAX_CONTENT_READ_BYTES) {
                return null;
            }
            int lengthPosition = parcel.dataPosition() - 4;
            int dataPosition = parcel.dataPosition();
            // Newer releases write an extra length before Parcel.writeBlob ([len][len][bytes]);
            // older releases write a byte array ([len][bytes]). Try the blob layout at dataPosition
            // first, then fall back across both positions and readers, accepting only a result that
            // decodes within bounds.
            for (int position : new int[]{dataPosition, lengthPosition}) {
                for (boolean blob : new boolean[]{true, false}) {
                    byte[] candidate = readParcelBytes(parcel, position, blob);
                    if (candidate == null || candidate.length == 0
                            || candidate.length > MAX_CONTENT_READ_BYTES) {
                        if (candidate != null) {
                            Arrays.fill(candidate, (byte) 0);
                        }
                        continue;
                    }
                    try {
                        Bitmap decoded = decodeBoundedBitmap(candidate, maxEdge);
                        if (decoded != null) {
                            return decoded;
                        }
                    } finally {
                        Arrays.fill(candidate, (byte) 0);
                    }
                }
            }
            return null;
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return null;
        } finally {
            parcel.recycle();
        }
    }

    private static byte[] readParcelBytes(Parcel parcel, int position, boolean blob) {
        try {
            parcel.setDataPosition(position);
            return blob ? parcel.readBlob() : parcel.createByteArray();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static Bitmap decodeBoundedBitmap(byte[] bytes, int maxEdge) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_CONTENT_READ_BYTES) {
            return null;
        }
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth < 1 || options.outHeight < 1
                    || Math.max(options.outWidth, options.outHeight) > MAX_BITMAP_EDGE_LIMIT) {
                return null;
            }
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    /**
     * Encodes an attachment bitmap within {@value #MAX_BYTES} bytes.
     *
     * <p>{@link BulletinDistributorCodec.Bulletin#withImage(byte[])} and
     * {@link BulletinDistributorCodec#prepareImageTransfer} natively accept both PNG ({@code .png})
     * and JPEG ({@code .jpg}). For bitmaps with genuine transparency (e.g. PNG/WebP stickers), PNG
     * is attempted first to preserve native alpha cleanly; if PNG exceeds the 64 KiB budget, the
     * bitmap is composited onto {@link NotificationRelayHelpers#WATCH_CARD_SURFACE_COLOR}
     * ({@code 0xFF1C1C1E}) before JPEG encoding instead of dropping alpha to pitch black.</p>
     */
    private static byte[] encode(Bitmap source) {
        if (source == null || source.isRecycled() || source.getWidth() < 1 || source.getHeight() < 1) {
            return null;
        }
        int edge = MAX_EDGE;
        boolean checkedAlpha = false;
        boolean hasTransparency = false;
        while (edge >= 32) {
            float scale = Math.min(1f, (float) edge / Math.max(source.getWidth(), source.getHeight()));
            Bitmap image = Bitmap.createScaledBitmap(
                    source,
                    Math.max(1, Math.round(source.getWidth() * scale)),
                    Math.max(1, Math.round(source.getHeight() * scale)),
                    true);
            try {
                if (!checkedAlpha) {
                    hasTransparency = hasTransparentPixels(image);
                    checkedAlpha = true;
                }
                if (hasTransparency && edge >= 256) {
                    ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
                    if (image.compress(Bitmap.CompressFormat.PNG, 100, pngOut)) {
                        byte[] pngBytes = pngOut.toByteArray();
                        if (pngBytes.length >= 8 && pngBytes.length <= MAX_BYTES) {
                            return pngBytes;
                        }
                        Arrays.fill(pngBytes, (byte) 0);
                    }
                    if (edge > 256) {
                        // Try one smaller PNG step (256px) for crisp transparent stickers before JPEG fallback.
                        edge /= 2;
                        continue;
                    }
                }
                Bitmap jpegTarget = image.hasAlpha()
                        ? compositeOntoSurface(image, NotificationRelayHelpers.WATCH_CARD_SURFACE_COLOR)
                        : image;
                try {
                    for (int quality : new int[]{85, 65, 45}) {
                        ByteArrayOutputStream output = new ByteArrayOutputStream();
                        if (!jpegTarget.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                            return null;
                        }
                        byte[] bytes = output.toByteArray();
                        if (bytes.length <= MAX_BYTES) {
                            return bytes;
                        }
                        Arrays.fill(bytes, (byte) 0);
                    }
                } finally {
                    if (jpegTarget != image) {
                        jpegTarget.recycle();
                    }
                }
            } finally {
                if (image != source) {
                    image.recycle();
                }
            }
            edge /= 2;
        }
        return null;
    }

    private static byte[] encodeAvatarPng(Bitmap source, int initialSize) {
        if (source == null || source.isRecycled() || source.getWidth() < 1 || source.getHeight() < 1) {
            return null;
        }
        int size = Math.max(24, Math.min(initialSize, 66));
        while (size >= 24) {
            Bitmap square = centerCropSquare(source, size);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (square.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    byte[] png = out.toByteArray();
                    if (png.length >= 8 && png.length <= MAX_AVATAR_BYTES) {
                        return png;
                    }
                    Arrays.fill(png, (byte) 0);
                }
            } finally {
                if (square != source) {
                    square.recycle();
                }
            }
            int nextSize = -1;
            for (int candidate : AVATAR_STEP_SIZES) {
                if (candidate < size) {
                    nextSize = candidate;
                    break;
                }
            }
            if (nextSize <= 0) {
                break;
            }
            size = nextSize;
        }
        return null;
    }

    private static Bitmap centerCropSquare(Bitmap source, int size) {
        int srcW = source.getWidth();
        int srcH = source.getHeight();
        if (srcW == size && srcH == size) {
            return source;
        }
        Bitmap dest = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(dest);
        int crop = Math.min(srcW, srcH);
        int srcLeft = (srcW - crop) / 2;
        int srcTop = (srcH - crop) / 2;
        Rect srcRect = new Rect(srcLeft, srcTop, srcLeft + crop, srcTop + crop);
        Rect dstRect = new Rect(0, 0, size, size);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.drawBitmap(source, srcRect, dstRect, paint);
        return dest;
    }

    private static boolean hasTransparentPixels(Bitmap bitmap) {
        if (bitmap == null || !bitmap.hasAlpha()) {
            return false;
        }
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            for (int x = 0; x < width; x++) {
                if ((row[x] >>> 24) < 0xFF) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Bitmap compositeOntoSurface(Bitmap source, int surfaceColor) {
        Bitmap flat = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(flat);
        canvas.drawColor(surfaceColor);
        canvas.drawBitmap(source, 0f, 0f, null);
        return flat;
    }
}
