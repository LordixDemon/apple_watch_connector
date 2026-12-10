package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.CallLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Read-only export of the most recent mobile calls. Never dials or writes the Android call log. */
final class AndroidCallHistorySource {
    interface Receiver { void call(NativeCallHistorySyncCodec.Call call) throws IOException; }

    // Android commonly leaves IS_READ null for completed calls. Only a missed call
    // with no read receipt should contribute an unread entry on the Watch.
    static boolean isRead(int androidType, Integer read) {
        return read == null ? androidType != CallLog.Calls.MISSED_TYPE : read != 0;
    }

    static int read(Context context, Receiver receiver) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Call history permission required");
        var uri = CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter("limit", "100").build();
        String[] projection = {CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION,
                CallLog.Calls.TYPE, CallLog.Calls.NUMBER_PRESENTATION, CallLog.Calls.IS_READ,
                CallLog.Calls.CACHED_NAME, CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME};
        int count = 0;
        try (var cursor = context.getContentResolver().query(uri, projection, null, null,
                CallLog.Calls.DATE + " DESC, " + CallLog.Calls._ID + " DESC")) {
            if (cursor == null) throw new IOException("Call history source unavailable");
            while (cursor.moveToNext()) {
                String component = cursor.getString(8);
                if (component != null && !component.isEmpty() && !component.startsWith("com.android.phone/")
                        && !component.startsWith("com.android.services.telephony/")) continue;
                int androidType = cursor.getInt(4);
                int status = switch (androidType) {
                    case CallLog.Calls.INCOMING_TYPE -> NativeCallHistorySyncCodec.CONNECTED_INCOMING;
                    case CallLog.Calls.OUTGOING_TYPE -> cursor.getLong(3) > 0
                            ? NativeCallHistorySyncCodec.CONNECTED_OUTGOING : NativeCallHistorySyncCodec.CANCELLED_OUTGOING;
                    case CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> NativeCallHistorySyncCodec.MISSED;
                    case CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> NativeCallHistorySyncCodec.ANSWERED_ELSEWHERE;
                    default -> 0;
                };
                if (status == 0) continue;
                int availability = cursor.getInt(5) == CallLog.Calls.PRESENTATION_ALLOWED ? NativeCallHistorySyncCodec.AVAILABLE
                        : cursor.getInt(5) == CallLog.Calls.PRESENTATION_RESTRICTED ? NativeCallHistorySyncCodec.BLOCKED
                        : NativeCallHistorySyncCodec.UNAVAILABLE;
                byte[] source = ("dev.applewatchandroid.bridge/recent-call/" + cursor.getLong(0) + ":" + cursor.getLong(2))
                        .getBytes(StandardCharsets.UTF_8);
                UUID identifier;
                try { identifier = UUID.nameUUIDFromBytes(source); }
                finally { Arrays.fill(source, (byte) 0); }
                receiver.call(new NativeCallHistorySyncCodec.Call(identifier,
                        cursor.isNull(1) ? "" : cursor.getString(1), cursor.getLong(2), cursor.getLong(3),
                        status, availability, isRead(androidType, cursor.isNull(6) ? null : cursor.getInt(6)),
                        cursor.getString(7)));
                count++;
            }
        }
        return count;
    }
}
