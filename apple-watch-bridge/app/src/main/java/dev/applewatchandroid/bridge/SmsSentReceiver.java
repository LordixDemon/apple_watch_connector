package dev.applewatchandroid.bridge;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.UUID;

/** Explicit immutable PendingIntent callback; never initiates or retries a carrier send. */
public final class SmsSentReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        var uri = intent.getData();
        if (uri == null || !"bridge-sms-result".equals(uri.getScheme()) || uri.getPathSegments().size() != 1) return;
        try (var ledger = new SmsSendLedger(context)) {
            String token = UUID.fromString(uri.getHost()).toString();
            int result = getResultCode();
            ledger.part(token, Integer.parseInt(uri.getLastPathSegment()), result == Activity.RESULT_OK);
            android.util.Log.i("WatchSms", "SMS SEND: carrier callback resultCode=" + result);
            OperationalWatchService.flushSmsResults();
        } catch (RuntimeException rejected) { android.util.Log.i("WatchSms", "Carrier callback rejected; contents/number logged=false."); }
    }
}
