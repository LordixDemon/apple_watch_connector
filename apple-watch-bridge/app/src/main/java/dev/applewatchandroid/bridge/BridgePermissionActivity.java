package dev.applewatchandroid.bridge;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** Only Android's system permission dialog; all application screens live in Flutter. */
public final class BridgePermissionActivity extends Activity {
    private static final String ACTION_MANAGE_HEALTH_PERMISSIONS =
            "android.health.connect.action.MANAGE_HEALTH_PERMISSIONS";
    private static final int REQUEST_CALENDAR_SETTINGS = 355;
    private long healthConnectRequestedAtMs;
    private long calendarRequestedAtMs;

    static boolean shouldOpenCalendarSettings(boolean granted, boolean showRationale, long elapsedMs) {
        return !granted && !showRationale && elapsedMs >= 0 && elapsedMs < 500L;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if ("healthConnect".equals(getIntent().getStringExtra("scope"))) {
            if (HealthConnectExport.available(this)) {
                String[] missing = java.util.Arrays.stream(HealthConnectExport.permissionsForCurrentSdk())
                        .filter(permission -> !HealthConnectExport.granted(this, permission)).toArray(String[]::new);
                if (missing.length > 0) {
                    if (state == null) {
                        healthConnectRequestedAtMs = android.os.SystemClock.elapsedRealtime();
                        requestPermissions(missing, 353);
                    }
                    return;
                }
                if (state == null) {
                    var manage = new android.content.Intent(ACTION_MANAGE_HEALTH_PERMISSIONS)
                            .putExtra(android.content.Intent.EXTRA_PACKAGE_NAME, getPackageName());
                    try {
                        startActivityForResult(manage, 354);
                        return;
                    } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                        // Fall through and finish cleanly.
                    }
                } else {
                    return;
                }
            }
            finish();
            return;
        }
        if ("notifications".equals(getIntent().getStringExtra("scope"))) {
            var component = new android.content.ComponentName(this, AppleWatchNotificationListenerService.class);
            var intent = new android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString());
            try { startActivityForResult(intent, 352); }
            catch (android.content.ActivityNotFoundException unavailable) {
                try { startActivityForResult(new android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), 352); }
                catch (android.content.ActivityNotFoundException missing) { finish(); }
            }
            return;
        }
        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
        String[] requested = "calls".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.CALL_PHONE}
                : "sms".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.READ_SMS, Manifest.permission.READ_PHONE_NUMBERS}
                : "smsSend".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.SEND_SMS}
                : "callHistory".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.READ_CALL_LOG}
                : "contacts".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.READ_CONTACTS}
                : "calendar".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.READ_CALENDAR}
                : "flash".equals(getIntent().getStringExtra("scope"))
                ? new String[]{Manifest.permission.CAMERA}
                : new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
                        Manifest.permission.POST_NOTIFICATIONS};
        for (String permission : requested) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (missing.isEmpty()) finish();
        else if (state == null) {
            if ("calendar".equals(getIntent().getStringExtra("scope"))) {
                calendarRequestedAtMs = android.os.SystemClock.elapsedRealtime();
            }
            requestPermissions(missing.toArray(new String[0]), 351);
        }
    }
    @Override protected void onActivityResult(int request, int result, android.content.Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 352) {
            var component = new android.content.ComponentName(this, AppleWatchNotificationListenerService.class);
            if (getSystemService(android.app.NotificationManager.class).isNotificationListenerAccessGranted(component)) {
                android.service.notification.NotificationListenerService.requestRebind(component);
            }
            CompanionSessionState.notificationRelayChanged();
            finish();
        } else if (request == 354) {
            HealthConnectExport.permissionsChanged(this);
            finish();
        } else if (request == REQUEST_CALENDAR_SETTINGS) {
            OperationalWatchService.refreshCalendar();
            finish();
        }
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 351) {
            OperationalWatchService.refreshSms();
            OperationalWatchService.refreshCallHistory();
            OperationalWatchService.refreshContacts();
            OperationalWatchService.refreshCalendar();
            BridgeIpcDispatcher.getInstance().refreshPhoneFindState();
            if ("calendar".equals(getIntent().getStringExtra("scope"))) {
                long elapsed = calendarRequestedAtMs > 0
                        ? android.os.SystemClock.elapsedRealtime() - calendarRequestedAtMs
                        : -1L;
                if (shouldOpenCalendarSettings(
                        checkSelfPermission(Manifest.permission.READ_CALENDAR)
                                == PackageManager.PERMISSION_GRANTED,
                        shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR),
                        elapsed)) {
                    var manage = new android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + getPackageName()));
                    try {
                        startActivityForResult(manage, REQUEST_CALENDAR_SETTINGS);
                        return;
                    } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                        // Fall through and finish cleanly.
                    }
                }
            }
            finish();
        }
        if (code == 353) {
            HealthConnectExport.permissionsChanged(this);
            boolean anyGranted = false;
            if (results != null) {
                for (int r : results) {
                    if (r == PackageManager.PERMISSION_GRANTED) { anyGranted = true; break; }
                }
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - healthConnectRequestedAtMs;
            if (!anyGranted && healthConnectRequestedAtMs > 0 && elapsed < 500L) {
                // System silently auto-denied (e.g. permanently denied); open Health Connect management screen.
                var manage = new android.content.Intent(ACTION_MANAGE_HEALTH_PERMISSIONS)
                        .putExtra(android.content.Intent.EXTRA_PACKAGE_NAME, getPackageName());
                try {
                    startActivityForResult(manage, 354);
                    return;
                } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                    // Fall through and finish cleanly.
                }
            }
            finish();
        }
    }
}
