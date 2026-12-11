package dev.applewatchandroid.bridge;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.util.Log;

/** Resume an owner-enabled connection once credential-protected storage is available. */
public final class OperationalBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        SharedPreferences prefs = context.getSharedPreferences("watch_operating_mode", Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean("operational_service_enabled", false);
        String confirmedPairing = prefs.getString("owner_confirmed_pairing", null);
        boolean hasBluetoothConnect = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
        boolean hasPermittedUsb = !hasBluetoothConnect && UsbBluetoothAccess.hasPermittedAdapter(context);
        if (!shouldResume(intent.getAction(), enabled, confirmedPairing, hasBluetoothConnect, hasPermittedUsb)) {
            return;
        }

        try {
            context.startForegroundService(new Intent(context, OperationalWatchService.class)
                    .setAction(OperationalWatchService.ACTION_START));
        } catch (IllegalStateException | SecurityException unavailable) {
            // Keep the owner's setting so opening Companion can retry.
            Log.w("WatchBridge", "Saved connection resume unavailable: "
                    + unavailable.getClass().getSimpleName());
        }
    }

    static boolean isReconnectBroadcast(String action) {
        return Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
    }

    static boolean shouldResume(
            String action,
            boolean serviceEnabled,
            String confirmedPairing,
            boolean hasBluetoothConnect,
            boolean hasPermittedUsbAdapter) {
        if (!isReconnectBroadcast(action)) return false;
        if (!serviceEnabled) return false;
        if (confirmedPairing == null || confirmedPairing.isBlank()) return false;
        return hasBluetoothConnect || hasPermittedUsbAdapter;
    }
}
