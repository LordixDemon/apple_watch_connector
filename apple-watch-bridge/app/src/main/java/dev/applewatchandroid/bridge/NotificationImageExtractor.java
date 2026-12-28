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
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
            int width,
            int height,
            String failureReason) {
        boolean attached() {
            return bytes != null && bytes.length > 0;
        }

        String diagnosticCode() {
            return attached()
                    ? NotificationRelayHelpers.imageAttachedCode(source, bytes)
                    : NotificationRelayHelpers.imageDroppedCode(source, failureReason);
        }

        void clear() {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private record ImageSource(NotificationRelayHelpers.ImageSourceKind kind, String descriptor) { }

    /**
     * Returns a stable descriptor for the notification's body/attachment image source, or
     * {@code null} when no attachment image source is present (enabling zero-I/O fast path).
     */
    static String describeImageSource(Notification notification) {
        return describeImageSource(null, notification);
    }

    static String describeImageSource(Context context, Notification notification) {
        ImageSource source = imageSource(context, notification);
        return source == null ? null : source.descriptor;
    }

    private static ImageSource imageSource(Context context, Notification notification) {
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
                String signature = iconSignature(context, icon);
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
                if (largeIcon != null) {
                    String signature = iconSignature(context, largeIcon);
                    if (signature != null) {
                        return new ImageSource(
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                NotificationRelayHelpers.IMAGE_SOURCE_LARGE_ICON + signature);
                    }
                }
            }
        } catch (RuntimeException ignored) {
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
            return new Extraction(
                    null, NotificationRelayHelpers.ImageSourceKind.NONE, 0, 0, "no_source");
        }
        try {
            Bitmap picture = notification.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            if (isValidBitmap(picture)) {
                byte[] bytes = encode(picture);
                return bytes == null
                        ? new Extraction(
                                null,
                                NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP,
                                0,
                                0,
                                "encode_failed")
                        : new Extraction(
                                bytes,
                                NotificationRelayHelpers.ImageSourceKind.PICTURE_BITMAP,
                                picture.getWidth(),
                                picture.getHeight(),
                                null);
            }
            Icon icon = notification.extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
            if (icon != null) {
                byte[] bytes = extractIconBytes(context, icon);
                if (bytes != null) {
                    return new Extraction(
                            bytes,
                            NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                            0,
                            0,
                            null);
                }
                if (iconSignature(context, icon) != null) {
                    return new Extraction(
                            null,
                            NotificationRelayHelpers.ImageSourceKind.PICTURE_ICON,
                            0,
                            0,
                            iconFailureReason(icon));
                }
            }
            // Bug #4: inspect ONLY the latest message in MessagingStyle; never attach stale older photos.
            Uri latestUri = latestMessagingImageUri(notification.extras);
            if (latestUri != null) {
                Bitmap decoded = contentBitmap(context, latestUri, MAX_EDGE, CONTENT_TIMEOUT_MS);
                if (decoded == null) {
                    return new Extraction(
                            null,
                            NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                            0,
                            0,
                            "decode_failed");
                }
                try {
                    if (!isValidBitmap(decoded)) {
                        return new Extraction(
                                null,
                                NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                                0,
                                0,
                                "decode_failed");
                    }
                    byte[] bytes = encode(decoded);
                    return bytes == null
                            ? new Extraction(
                                    null,
                                    NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                                    0,
                                    0,
                                    "encode_failed")
                            : new Extraction(
                                    bytes,
                                    NotificationRelayHelpers.ImageSourceKind.MESSAGING_URI,
                                    decoded.getWidth(),
                                    decoded.getHeight(),
                                    null);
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
            return new Extraction(
                    null, NotificationRelayHelpers.ImageSourceKind.NONE, 0, 0, "decode_failed");
        }
        return new Extraction(
                null, NotificationRelayHelpers.ImageSourceKind.NONE, 0, 0, "no_source");
    }

    private static byte[] extractIconBytes(Context context, Icon icon) {
        if (icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            return contentImage(context, icon.getUri());
        }
        Drawable drawable;
        try {
            drawable = icon.loadDrawable(context);
        } catch (RuntimeException unavailable) {
            return null;
        }
        return drawable == null ? null : encodeDrawable(drawable);
    }

    private static String iconFailureReason(Icon icon) {
        if (icon != null
                && (icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP)) {
            Uri uri = icon.getUri();
            return uri == null || !"content".equals(uri.getScheme())
                    ? "unsupported_uri"
                    : "decode_failed";
        }
        return "decode_failed";
    }

    private static Extraction extractLargeIcon(Context context, Icon icon) {
        if (icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            Uri uri = icon.getUri();
            if (uri == null || !"content".equals(uri.getScheme())) {
                return new Extraction(
                        null,
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        0,
                        0,
                        "unsupported_uri");
            }
            Bitmap decoded = contentBitmap(context, uri, MAX_EDGE, CONTENT_TIMEOUT_MS);
            if (decoded == null) {
                return new Extraction(
                        null,
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        0,
                        0,
                        "decode_failed");
            }
            try {
                if (!NotificationRelayHelpers.isUsableLargeIconDimensions(
                        decoded.getWidth(), decoded.getHeight())) {
                    return new Extraction(
                            null,
                            NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                            0,
                            0,
                            "too_small");
                }
                byte[] bytes = encode(decoded);
                return bytes == null
                        ? new Extraction(
                                null,
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                0,
                                0,
                                "encode_failed")
                        : new Extraction(
                                bytes,
                                NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                                decoded.getWidth(),
                                decoded.getHeight(),
                                null);
            } finally {
                decoded.recycle();
            }
        }
        Drawable drawable;
        try {
            drawable = icon.loadDrawable(context);
        } catch (RuntimeException unavailable) {
            return new Extraction(
                    null,
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    0,
                    0,
                    "decode_failed");
        }
        if (drawable == null) {
            return new Extraction(
                    null,
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    0,
                    0,
                    "decode_failed");
        }
        int width = drawable.getIntrinsicWidth();
        int height = drawable.getIntrinsicHeight();
        if (width < 1 || height < 1) {
            return new Extraction(
                    null,
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    0,
                    0,
                    "decode_failed");
        }
        if (Math.max(width, height) > MAX_BITMAP_EDGE_LIMIT) {
            return new Extraction(
                    null,
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    0,
                    0,
                    "too_large");
        }
        if (!NotificationRelayHelpers.isUsableLargeIconDimensions(width, height)) {
            return new Extraction(
                    null,
                    NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                    0,
                    0,
                    "too_small");
        }
        byte[] bytes = encodeDrawable(drawable);
        return bytes == null
                ? new Extraction(
                        null,
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        0,
                        0,
                        "encode_failed")
                : new Extraction(
                        bytes,
                        NotificationRelayHelpers.ImageSourceKind.LARGE_ICON,
                        width,
                        height,
                        null);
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
            int[] xs = {0, width - 1, 0, width - 1, width / 2};
            int[] ys = {0, 0, height - 1, height - 1, height / 2};
            for (int i = 0; i < xs.length; i++) {
                hash = 31 * hash + bitmap.getPixel(xs[i], ys[i]);
            }
        } catch (RuntimeException ignored) {
            // Width/height still keep the descriptor stable for hardware bitmaps.
        }
        return width + "x" + height + ":" + Integer.toHexString(hash);
    }

    private static String iconSignature(Context context, Icon icon) {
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
        if (context != null) {
            try {
                Drawable drawable = icon.loadDrawable(context);
                if (drawable instanceof BitmapDrawable bitmapDrawable
                        && isValidBitmap(bitmapDrawable.getBitmap())) {
                    return "bmp:" + bitmapSignature(bitmapDrawable.getBitmap());
                }
                if (drawable != null) {
                    return "draw:" + Math.max(0, drawable.getIntrinsicWidth())
                            + "x" + Math.max(0, drawable.getIntrinsicHeight());
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (type == Icon.TYPE_BITMAP) {
            return "bmp:unavailable";
        }
        if (type == Icon.TYPE_ADAPTIVE_BITMAP) {
            return "adaptive:unavailable";
        }
        if (type == Icon.TYPE_DATA) {
            return "data";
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
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (Exception | OutOfMemoryError unavailable) {
            // Revoked or unreadable content URIs must not suppress notification text.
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
