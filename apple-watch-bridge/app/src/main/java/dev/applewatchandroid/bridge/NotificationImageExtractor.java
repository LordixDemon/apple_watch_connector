package dev.applewatchandroid.bridge;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.Icon;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Only media already exposed by the Android notification; never fetches remote URLs. */
final class NotificationImageExtractor {
    private static final int MAX_EDGE = 512, MAX_BYTES = 65_536;
    private static final long CONTENT_TIMEOUT_MS = 1_500L;
    private static final ExecutorService CONTENT_IO = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "watch-notif-image-io");
        thread.setDaemon(true);
        return thread;
    });

    static byte[] extract(Context context, Notification notification) {
        if (context == null || notification == null || notification.extras == null) return null;
        try {
            Bitmap picture = notification.extras.getParcelable(Notification.EXTRA_PICTURE, Bitmap.class);
            if (picture != null && !picture.isRecycled() && picture.getWidth() > 0 && picture.getHeight() > 0) {
                return encode(picture);
            }
            Icon icon = notification.extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon.class);
            if (icon != null) {
                if (icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP)
                    return contentImage(context, icon.getUri());
                var drawable = icon.loadDrawable(context);
                if (drawable != null) {
                    int width = Math.max(1, drawable.getIntrinsicWidth()), height = Math.max(1, drawable.getIntrinsicHeight());
                    if (Math.max(width, height) > 32768) return null;
                    float scale = Math.min(1f, (float) MAX_EDGE / Math.max(width, height));
                    Bitmap image = Bitmap.createBitmap(Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
                    try {
                        drawable.setBounds(0, 0, image.getWidth(), image.getHeight());
                        drawable.draw(new Canvas(image));
                        return encode(image);
                    } finally { image.recycle(); }
                }
            }
            var messages = Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                    notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES));
            for (int i = messages.size() - 1; i >= 0; i--) {
                var message = messages.get(i);
                var uri = message.getDataUri();
                if (uri == null || !"content".equals(uri.getScheme()) || message.getDataMimeType() == null
                        || !message.getDataMimeType().regionMatches(true,0,"image/",0,6)) continue;
                byte[] image = contentImage(context, uri);
                if (image != null) return image;
            }
        } catch (Exception | OutOfMemoryError unavailable) {
            // Missing URI grants or malformed media must not suppress its text.
        }
        return null;
    }

    private static boolean isSelfProvider(Context context, Uri uri) {
        String authority = uri.getAuthority();
        if (authority == null || authority.isEmpty()) return true;
        try {
            ProviderInfo provider = context.getPackageManager().resolveContentProvider(authority, 0);
            if (provider != null && context.getPackageName().equals(provider.packageName)) return true;
        } catch (RuntimeException ignored) { }
        return authority.equals(context.getPackageName());
    }

    private static byte[] contentImage(Context context, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || isSelfProvider(context, uri)) return null;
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

    private static byte[] readContentImage(Context context, Uri uri) {
        try (var input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) return null;
            byte[] bytes = input.readNBytes(8 * 1024 * 1024 + 1);
            try {
                if (bytes.length > 8 * 1024 * 1024) return null;
                var options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (options.outWidth < 1 || options.outHeight < 1 || Math.max(options.outWidth, options.outHeight) > 32768) return null;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_EDGE)
                    options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (image != null) try { return encode(image); } finally { image.recycle(); }
            } finally { Arrays.fill(bytes, (byte) 0); }
        } catch (Exception | OutOfMemoryError unavailable) {
            // A revoked/missing newest URI must not hide an older readable attachment.
        }
        return null;
    }

    private static byte[] encode(Bitmap source) {
        if (source == null || source.isRecycled() || source.getWidth() < 1 || source.getHeight() < 1) return null;
        int edge = MAX_EDGE;
        while (edge >= 32) {
            float scale = Math.min(1f, (float) edge / Math.max(source.getWidth(), source.getHeight()));
            Bitmap image = Bitmap.createScaledBitmap(source, Math.max(1, Math.round(source.getWidth() * scale)),
                    Math.max(1, Math.round(source.getHeight() * scale)), true);
            try {
                for (int quality : new int[]{85, 65, 45}) {
                    var output = new ByteArrayOutputStream();
                    if (!image.compress(Bitmap.CompressFormat.JPEG, quality, output)) return null;
                    byte[] bytes = output.toByteArray();
                    if (bytes.length <= MAX_BYTES) return bytes;
                    Arrays.fill(bytes, (byte) 0);
                }
            } finally { if (image != source) image.recycle(); }
            edge /= 2;
        }
        return null;
    }
}
