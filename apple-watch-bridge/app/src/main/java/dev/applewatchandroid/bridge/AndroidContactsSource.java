package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.ContactsContract;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

/** Streams Contacts Provider vCards; never writes the phone's address book. */
final class AndroidContactsSource {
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
        String[] projection = {ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.CONTACT_LAST_UPDATED_TIMESTAMP};
        int count = 0;
        try (var cursor = resolver.query(uri, projection,
                ContactsContract.Contacts.LOOKUP_KEY + " IS NOT NULL", null, ContactsContract.Contacts._ID)) {
            if (cursor == null) throw new IOException("Contact source unavailable");
            while (cursor.moveToNext()) {
                String lookup = cursor.getString(0);
                // LOOKUP_KEY already contains escaped path data; appendPath would escape it twice.
                var vcardUri = android.net.Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, lookup)
                        .buildUpon().appendQueryParameter(ContactsContract.Contacts.QUERY_PARAMETER_VCARD_NO_PHOTO,
                                "true").build();
                byte[] bytes;
                try (var asset = resolver.openAssetFileDescriptor(vcardUri, "r")) {
                    if (asset == null) throw new IOException("Contact export unavailable");
                    try (var input = asset.createInputStream()) {
                        bytes = input.readNBytes(NativeAddressBookSyncCodec.MAX_VCARD_BYTES + 1);
                    }
                }
                try {
                    if (bytes.length == 0 || bytes.length > NativeAddressBookSyncCodec.MAX_VCARD_BYTES) {
                        throw new IOException("Contact export exceeds sync record bounds");
                    }
                    receiver.contact(NativeAddressBookSyncCodec.contactIdentifier(lookup), bytes, cursor.getLong(1));
                    count++;
                } finally { Arrays.fill(bytes, (byte) 0); }
            }
        }
        return count;
    }
}
