package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.ContactsContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.UUID;

/** Streams Contacts Provider vCards with bounded thumbnail photos; never writes the phone's address book. */
final class AndroidContactsSource {
    private static final int MAX_PHOTO_DIMENSION_PX = 128;
    private static final int MAX_RAW_PHOTO_BYTES = 256 * 1024;
    private static final int PRIMARY_JPEG_QUALITY = 78;
    private static final int FALLBACK_JPEG_QUALITY = 60;

    interface Receiver {
        /** vCard bytes are valid only during this callback. */
        void contact(UUID identifier, byte[] vcard, long modifiedAtMs) throws IOException;
    }

    static int read(Context context, Receiver receiver) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Contacts permission required");
        }
        var resolver = context.getContentResolver();
        var uri = ContactsContract.Contacts.CONTENT_URI;
        String[] projection = {
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP
        };
        int count = 0;
        try (var cursor = resolver.query(uri, projection,
                ContactsContract.Contacts.LOOKUP_KEY + " IS NOT NULL", null, ContactsContract.Contacts._ID)) {
            if (cursor == null) throw new IOException("Contact source unavailable");
            while (cursor.moveToNext()) {
                long contactId = cursor.getLong(0);
                String lookup = cursor.getString(1);
                long modifiedAtMs = cursor.getLong(2);
                // LOOKUP_KEY already contains escaped path data; appendPath would escape it twice.
                // Keep NO_PHOTO on CONTENT_VCARD_URI so full-resolution photos never blow the 94 KB batch cap.
                var vcardUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, lookup)
                        .buildUpon().appendQueryParameter(ContactsContract.Contacts.QUERY_PARAMETER_VCARD_NO_PHOTO,
                                "true").build();
                byte[] bytes;
                try (var asset = resolver.openAssetFileDescriptor(vcardUri, "r")) {
                    if (asset == null) throw new IOException("Contact export unavailable");
                    try (var input = asset.createInputStream()) {
                        bytes = input.readNBytes(NativeAddressBookSyncCodec.MAX_VCARD_BYTES + 1);
                    }
                }
                byte[] photoJpeg = null;
                try {
                    if (bytes.length == 0 || bytes.length > NativeAddressBookSyncCodec.MAX_VCARD_BYTES) {
                        throw new IOException("Contact export exceeds sync record bounds");
                    }
                    photoJpeg = readThumbnailJpeg(resolver,
                            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId));
                    if (photoJpeg != null) {
                        byte[] enriched = NativeAddressBookSyncCodec.injectJpegPhoto(bytes, photoJpeg);
                        if (enriched != bytes) {
                            Arrays.fill(bytes, (byte) 0);
                            bytes = enriched;
                        }
                    }
                    receiver.contact(NativeAddressBookSyncCodec.contactIdentifier(lookup), bytes, modifiedAtMs);
                    count++;
                } finally {
                    if (photoJpeg != null) Arrays.fill(photoJpeg, (byte) 0);
                    Arrays.fill(bytes, (byte) 0);
                }
            }
        }
        return count;
    }

    /** Best-effort <=128x128 JPEG thumbnail capped at 16 KB; never fails contact sync. */
    private static byte[] readThumbnailJpeg(ContentResolver resolver, Uri contactUri) {
        byte[] raw = null;
        Bitmap decoded = null;
        Bitmap scaled = null;
        try {
            try (InputStream stream = ContactsContract.Contacts.openContactPhotoInputStream(
                    resolver, contactUri, false)) {
                if (stream == null) return null;
                raw = stream.readNBytes(MAX_RAW_PHOTO_BYTES + 1);
            }
            if (raw.length == 0 || raw.length > MAX_RAW_PHOTO_BYTES) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / (sample * 2) >= MAX_PHOTO_DIMENSION_PX) {
                sample *= 2;
            }
            opts.inSampleSize = sample;
            decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (decoded == null) return null;

            int width = decoded.getWidth();
            int height = decoded.getHeight();
            if (width <= 0 || height <= 0) return null;
            if (width > MAX_PHOTO_DIMENSION_PX || height > MAX_PHOTO_DIMENSION_PX) {
                float ratio = Math.min(
                        (float) MAX_PHOTO_DIMENSION_PX / width,
                        (float) MAX_PHOTO_DIMENSION_PX / height);
                int targetW = Math.max(1, Math.round(width * ratio));
                int targetH = Math.max(1, Math.round(height * ratio));
                scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true);
            } else {
                scaled = decoded;
            }
            byte[] jpeg = compressBoundedJpeg(scaled, PRIMARY_JPEG_QUALITY);
            if (jpeg != null) return jpeg;
            return compressBoundedJpeg(scaled, FALLBACK_JPEG_QUALITY);
        } catch (Exception | OutOfMemoryError ignored) {
            return null;
        } finally {
            if (scaled != null && scaled != decoded && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (decoded != null && !decoded.isRecycled()) {
                decoded.recycle();
            }
            if (raw != null) {
                Arrays.fill(raw, (byte) 0);
            }
        }
    }

    private static byte[] compressBoundedJpeg(Bitmap bitmap, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
            return null;
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length == 0 || bytes.length > NativeAddressBookSyncCodec.MAX_PHOTO_JPEG_BYTES) {
            Arrays.fill(bytes, (byte) 0);
            return null;
        }
        return bytes;
    }
}
