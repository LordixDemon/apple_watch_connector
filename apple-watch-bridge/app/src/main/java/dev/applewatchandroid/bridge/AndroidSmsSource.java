package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Telephony;
import android.telephony.PhoneNumberUtils;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Read-only received SMS export. Google Messages/RCS private stores are never queried. */
final class AndroidSmsSource {
    static final int LIMIT = 100;
    static final class NumberRequired extends IOException {}
    static final class SimRequired extends IOException {}

    static String normalizeReceivingNumber(String number) {
        if (number == null || number.length() > 128) throw new IllegalArgumentException("Invalid receiving number");
        if (number.isBlank()) return "";
        if (!number.matches("[+0-9() .-]+")) throw new IllegalArgumentException("Invalid receiving number");
        String normalized = PhoneNumberUtils.normalizeNumber(number);
        if (!normalized.matches("\\+?[0-9]{3,20}")) throw new IllegalArgumentException("Invalid receiving number");
        return normalized;
    }

    static List<NativeSmsRelayCodec.Incoming> read(Context context, String fallbackNumber) throws IOException {
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("SMS permission required");
        int subscription = SubscriptionManager.getDefaultSmsSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(subscription)) throw new SimRequired();
        String number = "";
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED) {
            try { number = normalizeReceivingNumber(context.getSystemService(SubscriptionManager.class).getPhoneNumber(subscription)); }
            catch (SecurityException | IllegalArgumentException unavailable) { /* Optional manual receiving identity below. */ }
        }
        if (number.isEmpty()) number = normalizeReceivingNumber(fallbackNumber);
        if (number.isEmpty()) throw new NumberRequired();
        String country = context.getSystemService(TelephonyManager.class).createForSubscriptionId(subscription).getSimCountryIso();
        if (country == null || !country.matches("[a-zA-Z]{2}")) country = Locale.getDefault().getCountry();
        if (!country.matches("[a-zA-Z]{2}")) throw new IOException("SIM country unavailable");
        country = country.toLowerCase(Locale.ROOT);
        String[] projection = {Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE};
        var result = new ArrayList<NativeSmsRelayCodec.Incoming>();
        // Include legacy rows with no SIM assignment, using the currently selected default SMS SIM identity.
        String selection = "(" + Telephony.Sms.SUBSCRIPTION_ID + " = ? OR " + Telephony.Sms.SUBSCRIPTION_ID
                + " < 0 OR " + Telephony.Sms.SUBSCRIPTION_ID + " IS NULL)";
        try (var cursor = context.getContentResolver().query(Telephony.Sms.Inbox.CONTENT_URI, projection,
                selection, new String[]{Integer.toString(subscription)}, Telephony.Sms.DATE + " DESC, " + Telephony.Sms._ID + " DESC")) {
            if (cursor == null) throw new IOException("SMS source unavailable");
            int visited = 0;
            while (visited++ < LIMIT && cursor.moveToNext()) {
                String sender = cursor.getString(1), body = cursor.getString(2);
                if (sender == null || sender.isBlank() || body == null || body.isEmpty()) continue;
                UUID id = UUID.nameUUIDFromBytes(("dev.applewatchandroid.bridge/incoming-sms/" + subscription
                        + "/" + cursor.getLong(0) + ":" + cursor.getLong(3)).getBytes(StandardCharsets.UTF_8));
                result.add(new NativeSmsRelayCodec.Incoming(id, sender, number, cursor.getLong(3), country, body));
            }
        }
        Collections.reverse(result);
        return result;
    }
}
