package dev.applewatchandroid.bridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns only confirmed, activated pairs. Never creates a pair or runs setup/activation. */
public final class OperationalWatchService extends Service implements OperationalSessionAccess {
    static final String UI_EVENT = "dev.applewatchandroid.bridge.OPERATIONAL_SERVICE_EVENT";
    static final String ACTION_START = "dev.applewatchandroid.bridge.START_OPERATIONAL";
    static final String ACTION_STOP = "dev.applewatchandroid.bridge.STOP_OPERATIONAL";
    static final String ACTION_STOP_PHONE_PING = "dev.applewatchandroid.bridge.STOP_PHONE_PING";
    static final String ACTION_LOCK_WATCH = "dev.applewatchandroid.bridge.ACTION_LOCK_WATCH";
    private static final String CHANNEL = BridgeConnectionNotification.CHANNEL;
    private static final int NOTIFICATION = 1;
    private static final String COMPANION = "dev.applewatchandroid.companion.apple_watch_companion";
    private static volatile OperationalWatchService active;
    private OperationalClockSync clocks;
    private volatile boolean rootClockTransport;

    static OperationalClockSync clockSync() {
        var service = active;
        return service == null || service.stopping ? null : service.clocks;
    }

    static boolean clockRootAvailable() {
        var service = active;
        return service != null && service.connected && service.rootClockTransport;
    }

    static void clockNotificationChanged(String packageName) {
        var clockSync = clockSync();
        if (clockSync != null) clockSync.notificationChanged(packageName);
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService sessionExecutor = Executors.newSingleThreadExecutor();

    // Only the serial observation worker reads/writes this checkpoint; it is not a native sync anchor.

    private final ThreadPoolExecutor commandExecutor = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32));
    private final AtomicBoolean sessionRunning = new AtomicBoolean();
    private volatile boolean stopping;
    private AndroidNowPlaying nowPlaying;
    private volatile boolean supportsModernServices;
    private volatile boolean connected;
    private volatile Process rootProcess;
    private volatile BufferedWriter rootInput;
    private volatile java.util.UUID transportEpoch;
    private WatchUnlockKeyPreflight unlockKeyPreflight;
    private BluetoothWatchUnlockAuthenticator bluetoothUnlock;
    private PhoneUnlocksWatchController phoneUnlocksWatch;
    private java.util.UUID phoneUnlocksWatchPair;
    private BridgeIdentityStore identityStore;
    private OperationalHealthController health;
    private OperationalPhoneFinder phone;
    private AndroidSmsSync sms;
    private AndroidSmsSender smsSender;
    private AndroidCallHistorySync callHistory;
    private AndroidContactsSync contacts;
    private AndroidCalendarSync calendar;

    private volatile String sessionPairing;
    private volatile String sessionProductType;
    private static final int MAX_PENDING_AUTH_MATERIAL = 8;
    private final java.util.Map<java.util.UUID, java.util.concurrent.CompletableFuture<WatchAnisetteMaterialIpcCodec.Material>>
            pendingAuthMaterial = new java.util.HashMap<>();
    private NotificationRelaySettings notificationSettings;
    private WatchSettingsStore watchSettingsStore;
    private final java.util.EnumMap<WatchSettingsCodec.Setting, Double> appliedWatchSettingTimestamps =
            new java.util.EnumMap<>(WatchSettingsCodec.Setting.class);

    private final BridgeIpcDispatcher.OnWatchSettingsListener watchSettingsListener = () -> {
        WatchSettingsStore store = watchSettingsStore;
        if (store == null) return;
        java.util.Map<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> observed =
                BridgeIpcDispatcher.getInstance().watchSettings();
        if (observed.isEmpty()) return;
        java.util.EnumMap<WatchSettingsCodec.Setting, WatchSettingsObservation.Value> delta =
                new java.util.EnumMap<>(WatchSettingsCodec.Setting.class);
        synchronized (appliedWatchSettingTimestamps) {
            for (var entry : observed.entrySet()) {
                WatchSettingsCodec.Setting setting = entry.getKey();
                WatchSettingsObservation.Value value = entry.getValue();
                if (setting == null || value == null) continue;
                double sourceTimestamp = value.sourceTimestamp();
                if (Double.isFinite(sourceTimestamp)) {
                    Double prevTs = appliedWatchSettingTimestamps.get(setting);
                    if (prevTs != null && sourceTimestamp <= prevTs) continue;
                    appliedWatchSettingTimestamps.put(setting, sourceTimestamp);
                }
                delta.put(setting, value);
            }
        }
        if (delta.isEmpty()) return;
        if (store.applyObservations(delta, System.currentTimeMillis())) {
            CompanionBridgeService.notifyStateChanged();
            log("WATCH SETTINGS persisted observed updates count=" + delta.size() + "; values logged=false.");
        }
    };

    private final BridgeIpcDispatcher.OnNotificationSettingsListener notificationSettingsListener =
            new BridgeIpcDispatcher.OnNotificationSettingsListener() {
                @Override
                public void onSetSectionInfoResponse() {
                    AppleWatchNotificationListenerService.sectionInfoResponseObserved();
                    log("WATCH SETTINGS: SetSectionInfoResponse observed; identifiers/content logged=false.");
                }

                @Override
                public void onSectionRemoved(String sectionId) {
                    NotificationRelaySettings settings = notificationSettings;
                    if (settings == null || !settings.isKnownPackageForWatchSettings(sectionId)) {
                        log("WATCH SETTINGS: RemoveSection ignored (unknown/disallowed section); identifiers/content logged=false.");
                        return;
                    }
                    AppleWatchNotificationListenerService.onWatchSectionRemoved(sectionId);
                    log("WATCH SETTINGS: RemoveSection cleared local sync cache; identifiers/content logged=false.");
                }

                @Override
                public void onAlertLevelChanged(String sectionId, int level, boolean mirror) {
                    NotificationRelaySettings settings = notificationSettings;
                    if (settings == null || !settings.isKnownPackageForWatchSettings(sectionId)) {
                        log("WATCH SETTINGS: alert level ignored (unknown/disallowed section); identifiers/content logged=false.");
                        return;
                    }
                    NotificationRelaySettings.WatchSettingSnapshot snapshot = settings.setAppAlertLevel(sectionId, level);
                    if (snapshot != null) {
                        AppleWatchNotificationListenerService.onWatchSettingApplied(sectionId, snapshot);
                        CompanionBridgeService.notifyStateChanged();
                        log("WATCH SETTINGS: alert level applied level=" + level + " mirror=" + mirror
                                + "; identifiers/content logged=false.");
                    }
                }

                @Override
                public void onGroupingChanged(String sectionId, int grouping) {
                    NotificationRelaySettings settings = notificationSettings;
                    if (settings == null || !settings.isKnownPackageForWatchSettings(sectionId)) {
                        log("WATCH SETTINGS: grouping ignored (unknown/disallowed section); identifiers/content logged=false.");
                        return;
                    }
                    NotificationRelaySettings.WatchSettingSnapshot snapshot = settings.setAppGrouping(sectionId, grouping);
                    if (snapshot != null) {
                        AppleWatchNotificationListenerService.onWatchSettingApplied(sectionId, snapshot);
                        CompanionBridgeService.notifyStateChanged();
                        log("WATCH SETTINGS: grouping applied grouping=" + grouping
                                + "; identifiers/content logged=false.");
                    }
                }

                @Override
                public void onSoundChanged(String sectionId, int sound) {
                    NotificationRelaySettings settings = notificationSettings;
                    if (settings == null || !settings.isKnownPackageForWatchSettings(sectionId)) {
                        log("WATCH SETTINGS: sound ignored (unknown/disallowed section); identifiers/content logged=false.");
                        return;
                    }
                    boolean enabled = sound != BulletinDistributorCodec.SOUND_OFF;
                    NotificationRelaySettings.WatchSettingSnapshot snapshot = settings.setAppSoundEnabled(sectionId, enabled);
                    if (snapshot != null) {
                        AppleWatchNotificationListenerService.onWatchSettingApplied(sectionId, snapshot);
                        CompanionBridgeService.notifyStateChanged();
                        log("WATCH SETTINGS: sound applied enabled=" + enabled
                                + "; identifiers/content logged=false.");
                    }
                }

                @Override
                public void onCriticalAlertChanged(String sectionId, int criticalAlertSetting) {
                    log("WATCH SETTINGS: critical alert observed setting=" + criticalAlertSetting
                            + "; identifiers/content logged=false.");
                }
            };

    static String currentPairing() {
        OperationalWatchService service = active;
        return service != null && service.connected ? service.sessionPairing : null;
    }

    /** Returns the paired Watch {@code productType} (e.g. {@code Watch7,5}), or {@code null} for default fallback. */
    static String pairedWatchProductType() {
        OperationalWatchService service = active;
        if (service != null) {
            String live = service.health != null ? service.health.observedProductType() : null;
            if (live != null && !live.isBlank()) {
                return live;
            }
            String fromRecord = service.sessionProductType;
            if (fromRecord != null && !fromRecord.isBlank()) {
                return fromRecord;
            }
        }
        String cached = CompanionSessionState.snapshot().getString("productType");
        return (cached != null && !cached.isBlank()) ? cached : null;
    }
    private int failures;
    /**
     * Set when the root shared-HCI host reported that this device cannot share
     * the controller (AIDL HAL, HIDL 1.0 only, or owner override). Kept for the
     * service lifetime so Bluetooth-ON reconnects do not relaunch the probe.
     */
    private volatile String rootSharedHciUnavailable;
    private boolean initialWifiRequested;
    private final Runnable reconnect = this::startSession;
    private final ReconnectSyncGate reconnectGate = new ReconnectSyncGate();
    private final Runnable readySync = this::synchronizeAfterReady;

    private void synchronizeAfterReady() {
        java.util.UUID epoch = transportEpoch;
        if (stopping || !connected || epoch == null) return;
        contacts.refresh();
        callHistory.refresh();
        if (supportsModernServices) calendar.refresh(false);
        sms.refresh();
        if (reconnectGate.due("device-about", sessionPairing, android.os.SystemClock.elapsedRealtime(),
                ReconnectSyncGate.DEVICE_ABOUT_INTERVAL_MS)) {
            sendCommand("REQUEST_DEVICE_ABOUT", java.util.UUID.randomUUID(), epoch);
        }
    }

    static void refreshContacts() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping) service.main.post(service.contacts::refresh);
    }

    static void refreshCallHistory() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping) service.main.post(service.callHistory::refresh);
    }

    static void refreshCalendar() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping && service.supportsModernServices && service.calendar != null) {
            service.main.post(() -> service.calendar.refresh(false));
        }
    }

    static void syncCalendar() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping && service.connected
                && service.supportsModernServices && service.transportEpoch != null
                && service.calendar != null && service.sessionPairing != null) {
            String preparedPair = service.calendar.prepareManualSync();
            if (preparedPair != null) {
                service.main.post(() -> service.calendar.startPreparedSync(preparedPair));
            }
        }
    }

    static void refreshSms() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping) service.main.post(service.sms::refresh);
    }

    static void flushSmsResults() {
        OperationalWatchService service = active;
        if (service != null && !service.stopping) service.main.post(service.smsSender::flush);
    }

    static void refreshMedia() {
        OperationalWatchService service = active;
        if (service != null && service.nowPlaying != null) {
            boolean enabled = service.supportsModernServices && new NotificationRelaySettings(service).nowPlayingEnabled();
            service.nowPlaying.transport(enabled && AppleWatchNotificationListenerService.listenerConnected() ? readyEpoch() : null);
        }
    }

    static void refreshCounterparts() {
        OperationalWatchService service = active;
        var epoch = readyEpoch();
        if (service == null || epoch == null || !service.supportsModernServices) return;
        boolean weather = new NotificationRelaySettings(service).weatherMapsCompass();
        boolean calendar = AndroidCalendarSync.isEnabled(service);
        String cmd = weather
                ? WeatherCompanionCatalog.COMMAND
                : calendar ? WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND : WeatherCompanionCatalog.DISABLE;
        sendCommand(cmd, java.util.UUID.randomUUID(), epoch);
    }

    static boolean shouldAutoSyncInitialWifi(boolean rootTransport, boolean hasSavedCredentials) {
        return rootTransport || hasSavedCredentials;
    }

    static boolean isRunning() { return active != null && !active.stopping; }
    static boolean hasOwner() { return active != null; }
    static boolean nativeUnlockProbeReady() {
        var service=active;return service!=null && !service.stopping && service.connected && service.transportEpoch!=null;
    }
    private void updateUnlockAuthenticator() {
        if(bluetoothUnlock!=null) { bluetoothUnlock.cancelAuthorization();bluetoothUnlock.clearPhoneUnlocked(); }
        bluetoothUnlock=null;
        if (active != null && active != this) return;
        AndroidWatchUnlockAgent.authenticator(null);
        if(!connected || stopping || transportEpoch==null)return;
        try {
            bluetoothUnlock=new BluetoothWatchUnlockAuthenticator(this,AndroidWatchUnlockAgent.userId());
            AndroidWatchUnlockAgent.authenticator(bluetoothUnlock);
        }catch(Exception unavailable) { log("WATCH UNLOCK native enrollment unavailable; authorizationGranted=false; valuesLogged=false."); }
    }
    static void checkBluetoothUnlock(java.util.function.Consumer<android.os.Bundle> callback) {
        var service=active;
        if(service==null || service.stopping) {
            var result=new android.os.Bundle();result.putString("code","WATCH_DISCONNECTED");callback.accept(result);return;
        }
        service.main.post(()-> {
            if(service.bluetoothUnlock==null)service.updateUnlockAuthenticator();
            if(service.bluetoothUnlock==null) {
                var result=new android.os.Bundle();result.putString("code","WATCH_ENROLLMENT_UNAVAILABLE");callback.accept(result);
            }else service.bluetoothUnlock.check(callback);
        });
    }
    static void cancelBluetoothUnlockCheck() {
        var service=active;
        if(service!=null)service.main.post(()-> { if(service.bluetoothUnlock!=null)service.bluetoothUnlock.cancelCheck(); });
    }
    static boolean resetWatchUnlockEnrollment(Context context) {
        if(context==null)return false;
        AndroidWatchUnlockAgent.enabled(context,false);
        String pair=currentPairing();
        if(pair==null) {
            pair=context.getSharedPreferences("watch_operating_mode",Context.MODE_PRIVATE)
                    .getString("owner_confirmed_pairing",null);
        }
        boolean cleared=false;
        if(pair!=null) {
            try {
                WatchUnlockKeyStore.forget(context,java.util.UUID.fromString(pair));
                cleared=true;
            } catch(Exception ignored) { }
        }
        var service=active;
        if(service!=null)service.main.post(service::updateUnlockAuthenticator);
        return cleared;
    }
    static void enrollWatch(java.util.function.Consumer<android.os.Bundle> callback) {
        var service = active;
        if (service == null || !service.connected || service.stopping) {
            var result = new android.os.Bundle();
            result.putString("code", "WATCH_DISCONNECTED");
            callback.accept(result);
            return;
        }
        if (service.unlockKeyPreflight == null) service.unlockKeyPreflight = new WatchUnlockKeyPreflight(service);
        service.unlockKeyPreflight.start(result -> {
            if (result.getBoolean("nativePairingSaved")) service.updateUnlockAuthenticator();
            callback.accept(result);
        });
    }
    static boolean requestUnlockWake(java.util.UUID epoch,long deadline) {
        var service=active;
        return service!=null && service.enqueueCommand(WatchUnlockSession.WAKE_COMMAND,java.util.UUID.randomUUID(),epoch,deadline);
    }

    static void logUnlockAndroid(String message) {
        var service=active;
        if(service!=null)service.log("WATCH UNLOCK Android "+message+"; valuesLogged=false.");
    }

    static byte[] sealUnlockClassA(byte[] plaintext) throws Exception {
        OperationalWatchService service = active;
        if (service == null || service.stopping || !service.connected) {
            throw new IllegalStateException("Watch session unavailable for Class-A sealing");
        }
        return service.sealUnlockClassAInternal(plaintext);
    }

    private byte[] sealUnlockClassAInternal(byte[] plaintext) throws Exception {
        if (plaintext == null || health == null || identityStore == null) {
            throw new IllegalStateException("Class-A sealing unavailable");
        }
        byte[] peer = health.savedHealthPeerKey();
        if (peer == null || peer.length == 0) {
            throw new IllegalStateException("Verified Watch Class-A peer identity unavailable");
        }
        try {
            return identityStore.encryptHealthData(plaintext, peer);
        } finally {
            wipe(peer);
        }
    }

    static android.os.Bundle watchUnlockStatus(Context context) {
        android.os.Bundle result = AndroidWatchUnlockAgent.status(context);
        result.putString("lastPromptResult", AndroidWatchUnlockAgent.lastPromptResult(context));
        OperationalWatchService service = active;
        boolean watchConnected = service != null
                && !service.stopping
                && service.connected
                && service.transportEpoch != null;
        PhoneUnlocksWatchController controller = service == null ? null : service.phoneUnlocksWatch;
        boolean unlockWatchReady = watchConnected
                && service.supportsModernServices
                && controller != null
                && controller.live();
        boolean unlockWatchEnabled;
        if (controller != null) {
            unlockWatchEnabled = controller.enabled();
        } else {
            String pair = context.getSharedPreferences("watch_operating_mode", MODE_PRIVATE)
                    .getString("owner_confirmed_pairing", null);
            java.util.UUID pairUuid = null;
            if (pair != null && !pair.isEmpty()) {
                try {
                    pairUuid = java.util.UUID.fromString(pair);
                } catch (IllegalArgumentException ignored) {
                    pairUuid = null;
                }
            }
            unlockWatchEnabled = pairUuid != null
                    && PhoneUnlocksWatchController.hasEnabledKeysOnDisk(context, pairUuid);
        }
        boolean unlockWatchSetupPending = unlockWatchReady && controller.setupPending();
        result.putBoolean("watchConnected", watchConnected);
        result.putBoolean("unlockWatchReady", unlockWatchReady);
        result.putBoolean("unlockWatchEnabled", unlockWatchEnabled);
        result.putBoolean("unlockWatchSetupPending", unlockWatchSetupPending);
        result.putBoolean("unlockWatchWhenWorn", PhoneUnlocksWatchController.unlockWhenWorn(context));
        result.putBoolean("phoneDeviceSecure", PhoneUnlocksWatchController.isDeviceSecure(context));
        return result;
    }

    static String startUnlockWatchWithPhone(Context context) {
        if (!PhoneUnlocksWatchController.isDeviceSecure(context)) {
            return "INSECURE_DEVICE";
        }
        OperationalWatchService service = active;
        if (service == null || service.stopping || !service.connected || service.transportEpoch == null) {
            return "NOT_CONNECTED";
        }
        if (!service.supportsModernServices) {
            return "UNAVAILABLE";
        }
        if (service.phoneUnlocksWatch == null) {
            service.syncPhoneUnlocksWatch(true, service.transportEpoch);
        }
        return service.phoneUnlocksWatch == null ? "NOT_CONNECTED" : service.phoneUnlocksWatch.startSetup();
    }

    static void stopUnlockWatchWithPhone(Context context) {
        OperationalWatchService service = active;
        if (service != null && service.phoneUnlocksWatch != null) {
            service.phoneUnlocksWatch.disable();
        } else {
            PhoneUnlocksWatchController.disableDisconnected(context);
        }
    }

    static boolean setUnlockWatchWhenWorn(Context context, boolean value) {
        return PhoneUnlocksWatchController.setUnlockWhenWorn(context, value);
    }

    private void syncPhoneUnlocksWatch(boolean ready, java.util.UUID stateEpoch) {
        if (ready && connected && !stopping && supportsModernServices
                && stateEpoch != null && stateEpoch.equals(transportEpoch)
                && sessionPairing != null) {
            try {
                java.util.UUID pairUuid = java.util.UUID.fromString(sessionPairing);
                if (phoneUnlocksWatch == null || !pairUuid.equals(phoneUnlocksWatchPair)) {
                    if (phoneUnlocksWatch != null) {
                        phoneUnlocksWatch.close();
                    }
                    phoneUnlocksWatch = new PhoneUnlocksWatchController(this, pairUuid);
                    phoneUnlocksWatchPair = pairUuid;
                }
                phoneUnlocksWatch.transport(stateEpoch);
            } catch (IllegalArgumentException invalid) {
                if (phoneUnlocksWatch != null) {
                    phoneUnlocksWatch.transport(null);
                }
            }
        } else if (phoneUnlocksWatch != null) {
            phoneUnlocksWatch.transport(null);
        }
    }
    static boolean isConnected() { return active != null && active.connected; }
    static java.util.UUID readyEpoch() {
        OperationalWatchService service = active;
        return service != null && service.connected ? service.transportEpoch : null;
    }
    static java.util.UUID modernReadyEpoch() {
        OperationalWatchService service = active;
        return service != null && service.connected && service.supportsModernServices ? service.transportEpoch : null;
    }
    static void start(Context context) {
        context.startForegroundService(new Intent(context, OperationalWatchService.class).setAction(ACTION_START));
    }
    static void stop() {
        OperationalWatchService service = active;
        if (service != null) service.requestStop("owner");
    }

    /** Accepted into a bounded local queue is not Watch delivery. No setup commands are accepted. */
    static boolean sendCommand(String command) {
        return sendCommand(command, java.util.UUID.randomUUID());
    }
    static boolean sendCommand(String command, java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.enqueueCommand(command, requestId);
    }
    static boolean sendCommand(String command, java.util.UUID requestId, java.util.UUID expectedEpoch) {
        OperationalWatchService service = active;
        return expectedEpoch != null && service != null && service.enqueueCommand(command, requestId, expectedEpoch);
    }
    static boolean sendCommand(String command, java.util.UUID requestId, java.util.UUID expectedEpoch, long deadline) {
        OperationalWatchService service = active;
        return expectedEpoch != null && service != null
                && service.enqueueCommand(command, requestId, expectedEpoch, deadline);
    }

    /**
     * Writes a raw WatchConnectivity HAL command ({@code WC_SET_ALLOWLIST:},
     * {@code WC_SEND_STAGED:}, {@code WC_CANCEL_TRANSFER:}) directly to the synchronized
     * HAL stdin pipe, completely isolated from the 32-slot {@code commandExecutor}.
     */
    static boolean sendWatchConnectivityCommand(String rawWcLine) {
        if (!WatchConnectivityCodec.isRawWcCommand(rawWcLine)
                || rawWcLine.indexOf('\n') >= 0
                || rawWcLine.indexOf('\r') >= 0
                || rawWcLine.indexOf('\0') >= 0) {
            return false;
        }
        OperationalWatchService service = active;
        if (service == null || service.stopping || !service.connected) {
            return false;
        }
        BufferedWriter input = service.rootInput;
        java.util.UUID epoch = service.transportEpoch;
        if (input == null || epoch == null) {
            return false;
        }
        try {
            synchronized (input) {
                if (service.stopping || !service.connected || service.rootInput != input
                        || !epoch.equals(service.transportEpoch)) {
                    return false;
                }
                input.write(rawWcLine);
                input.write('\n');
                input.flush();
            }
            return true;
        } catch (IOException error) {
            service.log("OPERATIONAL WC command write failed; values logged=false.");
            return false;
        }
    }

    static boolean syncWatchConnectivityAllowlist(Context context, String pairId) {
        if (context == null || pairId == null || !WatchConnectivityCodec.isCanonicalUuid(pairId)) {
            return false;
        }
        java.io.File filesDir = context.getFilesDir();
        if (filesDir == null) {
            return false;
        }
        java.util.Set<String> allowlist = WatchConnectivityAllowlistStore.approvedWatchAppBundleIds(
                filesDir.toPath(), java.util.UUID.fromString(pairId));
        return sendWatchConnectivityCommand(WatchConnectivityCodec.formatSetAllowlistCommand(allowlist));
    }

    /**
     * Sends a private {@link WatchAccountSyncIpcCodec.Request} to the HAL stdin pipe without
     * allocating a Base64 {@link String} or logging any credential/PII bytes. Callers MUST
     * invoke this off the Android main thread. Ownership of {@code request} is transferred and
     * unconditionally closed in {@code finally}.
     */
    static boolean sendWatchAccountSync(WatchAccountSyncIpcCodec.Request request) {
        if (request == null) {
            return false;
        }
        OperationalWatchService service = active;
        if (service == null) {
            request.close();
            return false;
        }
        return service.sendWatchAccountSyncRequest(request);
    }

    /**
     * Loads the signed-in Apple Account vault off the main thread and enqueues an
     * {@code iTunesStore} or {@code AppleAccount} push to the Watch.
     */
    static boolean pushSignedInAccountToWatch(
            String accountType,
            byte[] optionalRawPasswordUtf8,
            byte[] optionalStorefrontUtf8,
            boolean skipInventoryCheck,
            java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.pushSignedInAccountToWatchInternal(
                accountType, optionalRawPasswordUtf8, optionalStorefrontUtf8, skipInventoryCheck, requestId);
    }

    /**
     * Loads the signed-in Apple Account vault off the main thread and enqueues an account
     * deletion command to the Watch.
     */
    static boolean deleteSignedInAccountFromWatch(
            String accountType,
            byte[] optionalTargetIdentifierUtf8,
            java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.deleteSignedInAccountFromWatchInternal(
                accountType, optionalTargetIdentifierUtf8, requestId);
    }

    /**
     * Replies to a pending Watch-initiated {@code prompt} with the user-supplied credential.
     * Callers MUST invoke this off the Android main thread.
     */
    static boolean respondWatchAccountPrompt(
            java.util.UUID promptIdn,
            byte[] credentialUtf8,
            java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.respondWatchAccountPromptInternal(
                promptIdn, credentialUtf8, requestId);
    }

    /**
     * Cancels a pending Watch-initiated {@code prompt}. Callers MUST invoke this off the
     * Android main thread.
     */
    static boolean cancelWatchAccountPrompt(
            java.util.UUID promptIdn,
            java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.cancelWatchAccountPromptInternal(promptIdn, requestId);
    }

    static boolean deleteAccountFromWatchWithRecord(
            AppleAccountVaultCodec.VaultRecord vault,
            String accountType,
            byte[] optionalTargetIdentifierUtf8,
            java.util.UUID requestId) {
        OperationalWatchService service = active;
        return service != null && service.deleteAccountFromWatchWithRecordInternal(
                vault, accountType, optionalTargetIdentifierUtf8, requestId);
    }

    static java.util.UUID requestWatchAccountsRefresh() {
        return requestWatchAccountsRefresh(readyEpoch());
    }

    static java.util.UUID requestWatchAccountsRefresh(java.util.UUID expectedEpoch) {
        return requestWatchAccountCommand(WatchAccountsInfoCodec.COMMAND_REFRESH, expectedEpoch);
    }

    static java.util.UUID requestWatchAnisetteRefresh() {
        return requestWatchAnisetteRefresh(readyEpoch());
    }

    static java.util.UUID requestWatchAnisetteRefresh(java.util.UUID expectedEpoch) {
        return requestWatchAccountCommand(WatchAccountsInfoCodec.COMMAND_FETCH_ANISETTE, expectedEpoch);
    }

    private static java.util.UUID requestWatchAccountCommand(String command, java.util.UUID expectedEpoch) {
        OperationalWatchService service = active;
        if (service == null || expectedEpoch == null || service.stopping || !service.connected) {
            return null;
        }
        java.util.UUID reqId = java.util.UUID.randomUUID();
        return sendCommand(command, reqId, expectedEpoch) ? reqId : null;
    }

    static WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDeviceBlocking(long timeoutMs) throws IOException {
        try (WatchAnisetteMaterialIpcCodec.Material material =
                     fetchWatchAuthMaterialBlocking(timeoutMs, true)) {
            WatchAccountsInfoCodec.WatchAkDevice dev = material.copyWatchDevice();
            if (dev == null) {
                throw new IOException("WATCH_ANISETTE_UNAVAILABLE");
            }
            return dev;
        }
    }

    static WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisetteBlocking(long timeoutMs) throws IOException {
        try (WatchAnisetteMaterialIpcCodec.Material material =
                     fetchWatchAuthMaterialBlocking(timeoutMs, false)) {
            WatchAnisetteCodec.AnisetteData anisette = material.copyAnisette();
            if (anisette == null) {
                throw new IOException("ANISETTE_FAILED");
            }
            return anisette;
        }
    }

    private static WatchAnisetteMaterialIpcCodec.Material fetchWatchAuthMaterialBlocking(
            long timeoutMs, boolean ensureWatchDevice) throws IOException {
        OperationalWatchService service = active;
        java.util.UUID epoch = readyEpoch();
        String pairText = currentPairing();
        if (service == null || epoch == null || pairText == null || service.stopping || !service.connected) {
            throw new IOException("WATCH_NOT_CONNECTED");
        }
        long clampedTimeout = WatchAuthMaterialAwaiter.clampTimeoutMs(timeoutMs);
        long startElapsed = android.os.SystemClock.elapsedRealtime();
        java.util.UUID pair = java.util.UUID.fromString(pairText);

        if (ensureWatchDevice) {
            WatchAccountsInfoCodec.Snapshot existing =
                    BridgeIpcDispatcher.getInstance().watchAccounts(pair, epoch);
            if (existing == null || !existing.watchDevicePresent()) {
                long waitBudget = WatchAuthMaterialAwaiter.deviceWaitBudgetMs(clampedTimeout);
                java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                BridgeIpcDispatcher.OnWatchAccountsListener listener = () -> {
                    WatchAccountsInfoCodec.Snapshot snap =
                            BridgeIpcDispatcher.getInstance().watchAccounts(pair, epoch);
                    if (snap != null && snap.watchDevicePresent()) {
                        latch.countDown();
                    }
                };
                BridgeIpcDispatcher.getInstance().addWatchAccountsListener(listener);
                try {
                    requestWatchAccountsRefresh();
                    WatchAccountsInfoCodec.Snapshot afterReq =
                            BridgeIpcDispatcher.getInstance().watchAccounts(pair, epoch);
                    if (afterReq == null || !afterReq.watchDevicePresent()) {
                        latch.await(waitBudget, TimeUnit.MILLISECONDS);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("ANISETTE_TIMEOUT");
                } finally {
                    BridgeIpcDispatcher.getInstance().removeWatchAccountsListener(listener);
                }
            }
        }

        if (service.stopping || !service.connected || !epoch.equals(service.transportEpoch)) {
            throw new IOException("WATCH_NOT_CONNECTED");
        }
        long elapsed = android.os.SystemClock.elapsedRealtime() - startElapsed;
        long remainingMs = Math.max(1_000L, clampedTimeout - elapsed);

        java.util.UUID reqId = java.util.UUID.randomUUID();
        return awaitAuthMaterialResult(
                service.pendingAuthMaterial,
                reqId,
                remainingMs,
                () -> sendCommand(WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL, reqId, epoch));
    }

    static WatchAnisetteMaterialIpcCodec.Material awaitAuthMaterialResult(
            java.util.Map<java.util.UUID, java.util.concurrent.CompletableFuture<WatchAnisetteMaterialIpcCodec.Material>> pendingMap,
            java.util.UUID reqId,
            long remainingMs,
            java.util.function.BooleanSupplier commandSender) throws IOException {
        return WatchAuthMaterialAwaiter.awaitResult(
                pendingMap,
                pendingMap,
                MAX_PENDING_AUTH_MATERIAL,
                null,
                reqId,
                remainingMs,
                commandSender,
                WatchAnisetteMaterialIpcCodec.Material::ok,
                WatchAnisetteMaterialIpcCodec.Material::errorCode);
    }

    boolean sendWatchAccountSyncRequest(WatchAccountSyncIpcCodec.Request request) {
        if (request == null) {
            return false;
        }
        byte[] frame = null;
        byte[] encoded = null;
        try (request) {
            if (!connected || stopping) {
                return false;
            }
            BufferedWriter input = rootInput;
            if (input == null) {
                return false;
            }
            frame = request.encode();
            encoded = Base64.encode(frame, Base64.NO_WRAP);
            synchronized (input) {
                if (!connected || stopping || rootInput != input
                        || !request.epoch().equals(transportEpoch)
                        || sessionPairing == null
                        || !request.pair().toString().equals(sessionPairing)) {
                    return false;
                }
                input.write(WatchAccountSyncIpcCodec.SEND_PREFIX);
                for (byte b : encoded) {
                    input.write(b & 0xff);
                }
                input.write('\n');
                input.flush();
            }
            return true;
        } catch (IOException | RuntimeException error) {
            log("OPERATIONAL Watch account sync write failed; values logged=false.");
            return false;
        } finally {
            wipe(encoded);
            wipe(frame);
        }
    }

    @FunctionalInterface
    private interface AccountSyncRequestFactory {
        WatchAccountSyncIpcCodec.Request build(java.util.UUID pair, java.util.UUID epoch, long deadlineMs)
                throws java.security.GeneralSecurityException, IOException;
    }

    private boolean sendWithActiveAccountSyncContext(
            java.util.UUID requestId,
            String failureAction,
            AccountSyncRequestFactory factory) {
        java.util.UUID epoch = transportEpoch;
        String pairText = sessionPairing;
        if (!connected || stopping || epoch == null || pairText == null || requestId == null) {
            return false;
        }
        try {
            java.util.UUID pair = java.util.UUID.fromString(pairText);
            long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
            WatchAccountSyncIpcCodec.Request request = factory.build(pair, epoch, deadlineMs);
            return request != null && sendWatchAccountSyncRequest(request);
        } catch (java.security.GeneralSecurityException | IOException | RuntimeException error) {
            log("OPERATIONAL Watch account sync " + failureAction + " failed; values logged=false.");
            return false;
        }
    }

    private boolean pushSignedInAccountToWatchInternal(
            String accountType,
            byte[] optionalRawPasswordUtf8,
            byte[] optionalStorefrontUtf8,
            boolean skipInventoryCheck,
            java.util.UUID requestId) {
        return sendWithActiveAccountSyncContext(requestId, "vault push", (pair, epoch, deadlineMs) -> {
            try (AppleAccountVaultCodec.VaultRecord vault = new AppleAccountVaultStore(this).load()) {
                if (vault == null) {
                    return null;
                }
                if (WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)) {
                    return WatchAccountSyncIpcCodec.fromVaultForITunesStore(
                            pair, epoch, requestId, deadlineMs, vault,
                            optionalRawPasswordUtf8, optionalStorefrontUtf8, skipInventoryCheck);
                }
                if (WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
                    return WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                            pair, epoch, requestId, deadlineMs, vault,
                            optionalRawPasswordUtf8, skipInventoryCheck);
                }
                return null;
            }
        });
    }

    private boolean deleteSignedInAccountFromWatchInternal(
            String accountType,
            byte[] optionalTargetIdentifierUtf8,
            java.util.UUID requestId) {
        if (!connected || stopping || transportEpoch == null || sessionPairing == null || requestId == null) {
            return false;
        }
        try (AppleAccountVaultCodec.VaultRecord vault = new AppleAccountVaultStore(this).load()) {
            return vault != null && deleteAccountFromWatchWithRecordInternal(
                    vault, accountType, optionalTargetIdentifierUtf8, requestId);
        } catch (java.security.GeneralSecurityException | IOException | RuntimeException error) {
            log("OPERATIONAL Watch account sync vault delete failed; values logged=false.");
            return false;
        }
    }

    private boolean deleteAccountFromWatchWithRecordInternal(
            AppleAccountVaultCodec.VaultRecord vault,
            String accountType,
            byte[] optionalTargetIdentifierUtf8,
            java.util.UUID requestId) {
        if (vault == null || vault.isDestroyed()) {
            return false;
        }
        return sendWithActiveAccountSyncContext(requestId, "record delete", (pair, epoch, deadlineMs) ->
                WatchAccountSyncIpcCodec.fromVaultForDelete(
                        pair, epoch, requestId, deadlineMs, vault, accountType, optionalTargetIdentifierUtf8));
    }

    private boolean respondWatchAccountPromptInternal(
            java.util.UUID promptIdn,
            byte[] credentialUtf8,
            java.util.UUID requestId) {
        if (promptIdn == null) {
            return false;
        }
        return sendWithActiveAccountSyncContext(requestId, "prompt response", (pair, epoch, deadlineMs) ->
                WatchAccountSyncIpcCodec.forPromptResponse(
                        pair, epoch, requestId, deadlineMs, promptIdn, credentialUtf8));
    }

    private boolean cancelWatchAccountPromptInternal(
            java.util.UUID promptIdn,
            java.util.UUID requestId) {
        if (promptIdn == null) {
            return false;
        }
        return sendWithActiveAccountSyncContext(requestId, "prompt cancel", (pair, epoch, deadlineMs) ->
                WatchAccountSyncIpcCodec.forPromptCancel(pair, epoch, requestId, deadlineMs, promptIdn));
    }
    static OperationalHealthController.PullOutcome pullHealth() {
        OperationalWatchService service = active;
        return service != null && service.health != null
                ? service.health.requestHealthPullStatus()
                : OperationalHealthController.PullOutcome.UNAVAILABLE;
    }
    static String healthHistoryStatus() {
        OperationalWatchService service = active;
        return service != null && service.health != null ? service.health.historyStatus() : "IDLE";
    }
    static OperationalHealthController.PullOutcome backfillHealthHistory() {
        OperationalWatchService service = active;
        return service != null && service.health != null
                ? service.health.requestHistoryBackfill()
                : OperationalHealthController.PullOutcome.UNAVAILABLE;
    }
    static boolean startLiveHeartRate() {
        OperationalWatchService service = active;
        return service != null && service.health != null && service.health.startLiveHeartRate();
    }
    static void stopLiveHeartRate() {
        OperationalWatchService service = active;
        if (service != null && service.health != null) service.health.stopLiveHeartRate();
    }
    static boolean triggerHeartRateMeasurement() {
        OperationalWatchService service = active;
        return service != null && service.health != null && service.health.triggerHeartRateMeasurement();
    }

    private boolean enqueueCommand(String command) {
        return enqueueCommand(command, java.util.UUID.randomUUID());
    }
    private boolean enqueueCommand(String command, java.util.UUID requestId) {
        return enqueueCommand(command, requestId, null);
    }
    private boolean enqueueCommand(String command, java.util.UUID requestId, java.util.UUID expectedEpoch) {
        return enqueueCommand(command, requestId, expectedEpoch, BridgeClock.elapsedRealtime() + 60_000);
    }
    private boolean enqueueCommand(String command, java.util.UUID requestId, java.util.UUID expectedEpoch, long deadline) {
        if (stopping || !connected || !OperationalCommandPolicy.isAllowed(command)) return false;
        BufferedWriter sessionInput = rootInput;
        java.util.UUID epoch = transportEpoch;
        if (epoch == null || sessionInput == null || requestId == null) return false;
        if (expectedEpoch != null && !expectedEpoch.equals(epoch)) return false;
        BridgeCommandCodec.Request request = new BridgeCommandCodec.Request(requestId, epoch,
                deadline, command);
        try {
            commandExecutor.execute(() -> {
                byte[] frame = BridgeCommandCodec.encode(request);
                try {
                    synchronized (sessionInput) {
                        if (stopping || !connected || rootInput != sessionInput || !epoch.equals(transportEpoch)
                                || BridgeClock.elapsedRealtime() >= request.deadlineMs()) {
                            operationStatus(new BridgeCommandCodec.Status(requestId, epoch, BridgeCommandCodec.Stage.EXPIRED));
                            return;
                        }
                        sessionInput.write(BridgeCommandCodec.REQUEST_PREFIX);
                        sessionInput.write(Base64.encodeToString(frame, Base64.NO_WRAP));
                        sessionInput.write('\n');
                        sessionInput.flush();
                    }
                } catch (IOException error) {
                    operationStatus(new BridgeCommandCodec.Status(requestId, epoch, BridgeCommandCodec.Stage.UNKNOWN));
                } finally { wipe(frame); }
            });
            return true;
        } catch (RejectedExecutionException full) {
            log("OPERATIONAL command queue full; command rejected, delivery unconfirmed.");
            return false;
        }
    }

    private final BroadcastReceiver commandReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            if ("dev.applewatchandroid.bridge.ACTION_STOP_BRIDGE".equals(intent.getAction())) {
                requestStop("app IPC");
            } else if ("dev.applewatchandroid.bridge.ACTION_PING_WATCH".equals(intent.getAction())) {
                if (!enqueueCommand("PING_WATCH")) log("PING rejected; no ready IDS session.");
            } else if ("dev.applewatchandroid.bridge.ACTION_SET_ACTIVE_FACE".equals(intent.getAction())) {
                String face = intent.getStringExtra("faceId");
                if (!enqueueCommand("SET_ACTIVE_FACE:" + (face == null ? "" : face))) log("Face command rejected.");
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        BridgeIpcDispatcher.getInstance().setNotificationActionLabels(
                getString(R.string.reply), getString(R.string.send));
        active = this;
        identityStore = new BridgeIdentityStore(this, this::log);
        notificationSettings = new NotificationRelaySettings(this);
        watchSettingsStore = new WatchSettingsStore(this);
        BridgeIpcDispatcher.getInstance().addNotificationSettingsListener(notificationSettingsListener);
        BridgeIpcDispatcher.getInstance().addWatchSettingsListener(watchSettingsListener);
        nowPlaying = new AndroidNowPlaying(this);
        health = new OperationalHealthController(this);
        sms = new AndroidSmsSync(this);
        smsSender = new AndroidSmsSender(this);
        callHistory = new AndroidCallHistorySync(this);
        contacts = new AndroidContactsSync(this);
        calendar = new AndroidCalendarSync(this);
        clocks = new OperationalClockSync(this);
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                getString(R.string.apple_watch_connection), NotificationManager.IMPORTANCE_LOW));
        phone = new OperationalPhoneFinder(this, () -> {
            if (!stopping) manager.notify(NOTIFICATION, notification(connected
                    ? getString(R.string.watch_connected) : getString(R.string.watch_disconnected)));
        });
        IntentFilter filter = new IntentFilter();
        filter.addAction("dev.applewatchandroid.bridge.ACTION_PING_WATCH");
        filter.addAction("dev.applewatchandroid.bridge.ACTION_SET_ACTIVE_FACE");
        filter.addAction("dev.applewatchandroid.bridge.ACTION_STOP_BRIDGE");
        // Same-app notification listener works even with no Activity. Companion authorization
        // will use a separate structured IPC boundary, not unrestricted raw commands.
        registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "dev.applewatchandroid.bridge.DISCOVER_NATIVE_SNAPSHOTS".equals(intent.getAction())) {
            // Fixed, read-only diagnostic through this non-exported service.
            // Share the existing writer/executor so no stdin frame interleaves.
            BufferedWriter input = rootInput;
            java.util.UUID epoch = transportEpoch;
            if (connected && !stopping && input != null && epoch != null) {
                try {
                    commandExecutor.execute(() -> {
                        try {
                            synchronized (input) {
                                if (!connected || stopping || rootInput != input || !epoch.equals(transportEpoch)) return;
                                input.write("DISCOVER_NATIVE_SNAPSHOTS\n");
                                input.flush();
                            }
                        } catch (IOException unavailable) {
                            log("APPLICATION SERVICE DISCOVERY: command delivery unconfirmed.");
                        }
                    });
                } catch (RejectedExecutionException full) {
                    log("APPLICATION SERVICE DISCOVERY: command queue full.");
                }
            } else log("APPLICATION SERVICE DISCOVERY: no ready operating session.");
            if (!sessionRunning.get()) { stopSelf(startId); return START_NOT_STICKY; }
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP_PHONE_PING.equals(intent.getAction())) {
            phone.stop("owner stop action");
            if (!sessionRunning.get()) { stopSelf(startId); return START_NOT_STICKY; }
            return START_STICKY;
        }
        if (intent != null && ACTION_LOCK_WATCH.equals(intent.getAction())) {
            PhoneUnlocksWatchController.UnlockedNotice.cancel(this);
            if (connected && !stopping && phoneUnlocksWatch != null) {
                phoneUnlocksWatch.lockNow();
            }
            if (!sessionRunning.get()) { stopSelf(startId); return START_NOT_STICKY; }
            return START_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            requestStop("notification");
            return START_NOT_STICKY;
        }
        if (intent == null && !getSharedPreferences("watch_operating_mode", MODE_PRIVATE)
                .getBoolean("operational_service_enabled", false)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION, notification(getString(R.string.connecting)),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (IllegalStateException | SecurityException unavailable) {
            // Preserve operational_service_enabled so opening Companion or a subsequent event can retry.
            log("OPERATIONAL foreground start unavailable: " + unavailable.getClass().getSimpleName());
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        CompanionSessionState.connection("CONNECTING");
        CompanionSessionState.refreshIdentity(this);
        if (!getSharedPreferences("watch_operating_mode", MODE_PRIVATE).edit()
                .putBoolean("operational_service_enabled", true).commit()) {
            log("OPERATIONAL service start refused: cannot persist owner start request.");
            requestStop("storage error");
            return START_NOT_STICKY;
        }
        startSession();
        return START_STICKY;
    }

    private Notification notification(String state) {
        return BridgeConnectionNotification.build(this, state, connected, phone != null && phone.active());
    }

    private void publishState(String state, boolean ready) {
        if (!ready) {
            drainPendingAuthMaterial("WATCH_NOT_CONNECTED");
            health.disconnect();
            transportEpoch = null;
            CompanionSessionState.softwareUpdate(null);
            synchronized (appliedWatchSettingTimestamps) {
                appliedWatchSettingTimestamps.clear();
            }
        }
        connected = ready;
        if (nowPlaying != null) refreshMedia();
        AppleWatchNotificationListenerService.transportState(ready && supportsModernServices ? transportEpoch : null);
        BridgeInCallService.transport(this, ready ? transportEpoch : null);
        CompanionSessionState.connection(ready ? "CONNECTED" : stopping ? "STOPPING" : "CONNECTING");
        BridgeIpcDispatcher.getInstance().updateConnectionState(ready, "Apple Watch");
        java.util.UUID stateEpoch = transportEpoch;
        main.post(() -> {
            main.removeCallbacks(readySync);
            if (ready && stateEpoch != null && stateEpoch.equals(transportEpoch)) {
                smsSender.connected();
                main.postDelayed(readySync, ReconnectSyncGate.SETTLE_MS);
            }
            if (!ready && unlockKeyPreflight != null) unlockKeyPreflight.disconnected();
            updateUnlockAuthenticator();
            syncPhoneUnlocksWatch(ready, stateEpoch);
            if (clocks != null) clocks.transportState(ready && connected, rootClockTransport);
            if (!ready && phone != null) phone.stop("transport disconnected");
            if (!stopping) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(state));
            sendBroadcast(new Intent(UI_EVENT).setPackage(getPackageName())
                    .putExtra("running", !stopping).putExtra("connected", ready));
            sendBroadcast(new Intent("dev.applewatchandroid.companion.ACTION_CONNECTION_STATE")
                    .setPackage(COMPANION).putExtra("connected", ready)
                    .putExtra("deviceName", "Apple Watch"));
        });
    }

    private void startSession() {
        if (stopping || !sessionRunning.compareAndSet(false, true)) return;
        sessionExecutor.execute(this::runSession);
    }

    private void runSession() {
        Process process = null;
        byte[] localIdentity = null;
        byte[] publicKeys = null;
        byte[] plaintext = null;
        CarPlayBluetoothHandoffClient handoff = null;
        android.os.ParcelFileDescriptor sharedHciFd = null;
        boolean handoffMayBePrepared = false;
        boolean transientBluetoothTransition = false;
        boolean rootShared = false;
        boolean resumed = false;
        boolean retry = false;
        boolean ready = false;
        try {
            String pairing = identityStore.operationalPairing();
            sessionPairing = pairing;
            if (pairing == null) throw new IOException(getString(R.string.no_confirmed_activated_pair));
            plaintext = identityStore.restorePlaintext();
            PairingSessionRecord record = PairingSessionRecord.parse(plaintext);
            try {
                OperationalSessionPolicy.requireMatchingActivatedPair(record, pairing);
                supportsModernServices = record.idsLinkKind() != dev.applewatchandroid.bridge.spi.IdsLinkKind.IDS_BT_LINK;
                sessionProductType = record.peerProductType();
            } finally { record.destroy(); }
            publicKeys = identityStore.publicBundle();
            byte[] bound = IdsMessageProtectionIdentity.bindPublicBundle(publicKeys, identityStore.idsIdentifier());
            wipe(publicKeys);
            publicKeys = bound;
            localIdentity = identityStore.localIdentity();
            // No-root modes: prefer an attached USB Bluetooth adapter, then a
            // native system shared HCI mux (stock Bluetooth stays ON, no root).
            String usbAdapter = UsbBluetoothAccess.attached(this)
                    ? UsbBluetoothAccess.requireAdapter(this, this::log) : null;
            sharedHciFd = usbAdapter == null
                    ? SharedHciAccess.tryOpen(this, this::log) : null;
            String transportKind;
            if (usbAdapter != null || sharedHciFd != null) {
                if (stopping) return;
                publishState(getString(R.string.connecting), false);
                String[] hostArgs = new String[]{"--acknowledge-target", HalHostArguments.TARGET,
                        "--operational-pairing", pairing};
                if (usbAdapter != null) {
                    transportKind = "USB HCI";
                    process = UsbHostProcess.start(this, hostArgs, usbAdapter);
                } else {
                    transportKind = "shared HCI";
                    android.os.ParcelFileDescriptor fdToTransfer = sharedHciFd;
                    sharedHciFd = null;
                    process = UsbHostProcess.startSharedHci(this, hostArgs, fdToTransfer);
                }
            } else {
                transportKind = "root";
                BluetoothManager manager = getSystemService(BluetoothManager.class);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                if (adapter == null) throw new IOException("Bluetooth adapter unavailable");
                int adapterState = adapter.getState();
                transientBluetoothTransition = adapterState == BluetoothAdapter.STATE_TURNING_ON
                        || adapterState == BluetoothAdapter.STATE_TURNING_OFF;
                CarPlayBluetoothHandoffClient.Status status = CarPlayBluetoothHandoffClient.Status.unavailable();
                if (adapterState == BluetoothAdapter.STATE_ON) {
                    handoff = new CarPlayBluetoothHandoffClient(getContentResolver());
                    status = handoff.status();
                }
                CarPlayHandoffDecision.Mode mode = CarPlayHandoffDecision.decide(
                        adapterState == BluetoothAdapter.STATE_OFF, adapterState == BluetoothAdapter.STATE_ON,
                        status.available, status.wifiReady, status.vehicleMediaActive, status.prepared);
                // Rooted coexistence: with Android Bluetooth ON and no CarPlay lease, the
                // shared-HCI backend keeps the phone's Bluetooth up. Devices that cannot
                // share (reported once by the root probe) keep the exclusive backend,
                // which needs Bluetooth OFF.
                rootShared = mode == CarPlayHandoffDecision.Mode.REFUSE
                        && adapterState == BluetoothAdapter.STATE_ON
                        && rootSharedHciUnavailable == null;
                if (mode == CarPlayHandoffDecision.Mode.REFUSE && !rootShared) {
                    throw new IOException(rootSharedHciUnavailable != null
                            ? "Turn Bluetooth off to connect: shared HCI is unavailable ("
                                    + rootSharedHciUnavailable + ")"
                            : "Bluetooth/CarPlay readiness gate refused startup");
                }
                boolean cooperative = mode == CarPlayHandoffDecision.Mode.COOPERATIVE_CARPLAY;
                if (cooperative) {
                    handoffMayBePrepared = true;
                    CarPlayBluetoothHandoffClient.Status prepared = handoff.prepare();
                    if (!prepared.available || !prepared.ready || !prepared.prepared) throw new IOException("CarPlay preparation failed");
                }
                if (stopping) return;
                publishState(getString(R.string.connecting), false);
                String entry = rootShared ? "RootBluetoothSharedHost"
                        : cooperative ? "RootBluetoothCarPlayLease" : "RootBluetoothHalHost";
                if (rootShared) transportKind = "root shared HCI";
                String command = "CLASSPATH=" + shellQuote(getApplicationInfo().sourceDir)
                        + " app_process " + shellQuote("-Dwatch.native.quic.path="
                            + getApplicationInfo().sourceDir + "!/lib/arm64-v8a/libwatch_replicator_quic.so")
                        + " /system/bin dev.applewatchandroid.bridge." + entry
                        + " --acknowledge-target " + HalHostArguments.TARGET
                        + " --operational-pairing " + shellQuote(pairing);
                process = new ProcessBuilder(RootShellCommand.arguments(command)).redirectErrorStream(true).start();
            }
            rootClockTransport = transportKind.startsWith("root");
            rootProcess = process;
            rootInput = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            // All credentials are validated before starting the host; no missing-record fresh fallback.
            writeEncoded("LOCAL_IDENTITY_V1:", localIdentity);
            writeEncoded("LOCAL_IDS_PUBLIC_KEYS_V1:", publicKeys);
            writeEncoded("RESTORED_PAIRING_SESSION_V2:", plaintext);
            wipe(plaintext); plaintext = null;
            wipe(localIdentity); localIdentity = null;
            wipe(publicKeys); publicKeys = null;
            if (stopping) writeLine("STOP");
            log("OPERATIONAL SERVICE " + transportKind
                    + " started; setup=false; activation=false; freshPairing=false.");
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("PAIRING_SESSION_V2:")) {
                        boolean stored = identityStore.storePairing(line.substring("PAIRING_SESSION_V2:".length()), pairing);
                        writeLine(stored ? "PAIRING-SESSION-STORED" : "PAIRING-SESSION-STORE-FAILED");
                        log("OPERATIONAL pairing checkpoint stored=" + stored + "; plaintext logged=false.");
                    } else if (line.startsWith("BOND_SECRET_V1:")) {
                        // Operational reconnect must retain its existing bond. Unexpected replacement
                        // material is refused, so it cannot silently replace the activated pair.
                        writeLine("BOND-STORE-FAILED");
                        log("OPERATIONAL unexpected new bond refused; existing keys retained.");
                    } else if (line.startsWith(FindMyPhoneIpcCodec.REQUEST_PREFIX)) {
                        phone.handlePhonePingRequest(line.substring(FindMyPhoneIpcCodec.REQUEST_PREFIX.length()));
                    } else if (line.startsWith(NativeNearbyGattProbeWire.EVENT)) {
                        String event = line;
                        var epoch = transportEpoch;
                        main.post(() -> {
                            if (epoch != null && epoch.equals(transportEpoch) && bluetoothUnlock != null)
                                bluetoothUnlock.receive(event);
                        });
                    } else if (line.startsWith(HealthDataEventCodec.PREFIX)) {
                        health.handleHealthData(line.substring(HealthDataEventCodec.PREFIX.length()));
                    } else if (line.startsWith(HealthPeerIdentityCodec.PREFIX)) {
                        health.handleHealthPeerIdentity(line.substring(HealthPeerIdentityCodec.PREFIX.length()));
                    } else if(line.startsWith(HealthOutboundIpcCodec.STATUS_PREFIX)) {
                        health.handleHealthSendStatus(line.substring(HealthOutboundIpcCodec.STATUS_PREFIX.length()));
                    } else if(line.startsWith(HealthRegistryObservationCodec.PREFIX)) {
                        health.handleHealthRegistryObservation(line.substring(HealthRegistryObservationCodec.PREFIX.length()));
                        String observedProduct = health.observedProductType();
                        if (observedProduct != null && !observedProduct.isBlank()) {
                            sessionProductType = observedProduct;
                        }
                    } else if (line.startsWith(SoftwareUpdateSession.PREFIX)) {
                        try {
                            String json = line.substring(SoftwareUpdateSession.PREFIX.length());
                            Object value = BoundedJson.decode(json.getBytes(java.nio.charset.StandardCharsets.UTF_8), 8192);
                            if (!ready || active != this || !connected || transportEpoch == null
                                    || !(value instanceof java.util.Map<?, ?> observation)
                                    || !pairing.equals(observation.get("pairId"))
                                    || !transportEpoch.toString().equals(observation.get("epoch")))
                                throw new IllegalArgumentException("Foreign update observation");
                            CompanionSessionState.softwareUpdate(json);
                        } catch (IllegalArgumentException invalid) { log("SOFTWARE UPDATE IPC rejected; values logged=false."); }
                    } else if (line.startsWith(WatchHardwareProperties.PREFIX)) {
                        try {
                            if (!ready || active != this || !connected || transportEpoch == null) {
                                throw new IllegalArgumentException("Hardware properties outside ready epoch");
                            }
                            WatchHardwareProperties.Properties props = WatchHardwareProperties.decodeJson(
                                    line.substring(WatchHardwareProperties.PREFIX.length()));
                            BridgeIpcDispatcher.getInstance().observeWatchDeviceProperties(props);
                        } catch (IllegalArgumentException invalid) {
                            log("WATCH DEVICE PROPERTIES IPC rejected; values logged=false.");
                        }
                    } else if (line.startsWith(SysdiagnoseArchiveInventory.IPC_PREFIX)) {
                        try {
                            if (!ready || active != this || !connected || transportEpoch == null) {
                                throw new IllegalArgumentException("Sysdiagnose inventory outside ready epoch");
                            }
                            SysdiagnoseArchiveInventory.Snapshot snapshot = SysdiagnoseArchiveInventory.decodeIpcJson(
                                    line.substring(SysdiagnoseArchiveInventory.IPC_PREFIX.length()));
                            BridgeIpcDispatcher.getInstance().observeSysdiagnoseInventory(snapshot);
                        } catch (IllegalArgumentException invalid) {
                            log("SYSDIAGNOSE INVENTORY IPC rejected; names logged=false.");
                        }
                    } else if (line.startsWith(WatchAnisetteMaterialIpcCodec.PREFIX)) {
                        handleWatchAuthMaterialLine(
                                line.substring(WatchAnisetteMaterialIpcCodec.PREFIX.length()),
                                ready,
                                pairing);
                    } else if (handleWatchAppSuiteBridgeLine(line, ready, pairing)) {
                        // Handled Watch Apps / Storage / Preferences / Install / Profiles / Connectivity IPC line.
                    } else if (line.equals(WorldClockSourceIpc.PREFERENCES_CHANGED)) {
                        var epoch = transportEpoch;
                        if (ready && rootClockTransport && epoch != null) main.post(() -> {
                            if (active == this && connected && epoch.equals(transportEpoch)) clocks.timerSourceChanged();
                        });
                    } else if (line.startsWith(NativePairedUnlockAction.RESULT_PREFIX)) {
                        String resultValue = line.substring(NativePairedUnlockAction.RESULT_PREFIX.length());
                        if ("ok".equals(resultValue) || "failed".equals(resultValue)) {
                            boolean ok = "ok".equals(resultValue);
                            var epoch = transportEpoch;
                            if (ready && epoch != null) {
                                main.post(() -> {
                                    if (active == this && connected && epoch.equals(transportEpoch)
                                            && phoneUnlocksWatch != null) {
                                        phoneUnlocksWatch.handleSetupPromptResult(ok);
                                    }
                                });
                            }
                        }
                    } else if (line.equals(WatchAlarmChangeHint.OUTPUT_HINT)) {
                        var epoch = transportEpoch;
                        if (ready && epoch != null) {
                            main.post(() -> {
                                if (active == this && connected && epoch.equals(transportEpoch) && clocks != null) {
                                    clocks.deliverWatchAlarmHint();
                                }
                            });
                        }
                    } else if (line.startsWith(WatchAlarmChangeHint.OUTPUT_ACTION)) {
                        WatchAlarmChangeHint.Action alarmAction = WatchAlarmChangeHint.parseActionLine(line);
                        var epoch = transportEpoch;
                        if (ready && epoch != null && alarmAction != null) {
                            main.post(() -> {
                                if (active == this && connected && epoch.equals(transportEpoch) && clocks != null) {
                                    clocks.deliverWatchAlarmAction(alarmAction);
                                }
                            });
                        }
                    } else if (line.startsWith(BridgeApplicationEventCodec.PREFIX)) {
                        handleApplicationEvent(line.substring(BridgeApplicationEventCodec.PREFIX.length()));
                    } else if (line.startsWith(MonogramMirrorIpcCodec.PREFIX)) {
                        byte[] frame = null;
                        try {
                            String encoded = line.substring(MonogramMirrorIpcCodec.PREFIX.length());
                            if (!ready || active != this || !connected || transportEpoch == null
                                    || encoded.length() > (MonogramMirrorIpcCodec.MAX_FRAME + 2) / 3 * 4)
                                throw new IllegalArgumentException("Monogram mirror outside ready epoch");
                            frame = Base64.decode(encoded, Base64.NO_WRAP);
                            var mirror = MonogramMirrorIpcCodec.decode(frame);
                            if (!mirror.pair().toString().equals(pairing) || !mirror.epoch().equals(transportEpoch))
                                throw new IllegalArgumentException("Foreign monogram mirror");
                            BridgeIpcDispatcher.getInstance().observeMonogramMirror(mirror);
                        } catch (IOException | IllegalArgumentException invalid) {
                            log("MONOGRAM MIRROR IPC refused; values logged=false.");
                        } finally { wipe(frame); }
                    } else if (line.startsWith(PigmentMirrorIpcCodec.PREFIX)) {
                        byte[] frame = null;
                        try {
                            String encoded = line.substring(PigmentMirrorIpcCodec.PREFIX.length());
                            if (!ready || active != this || !connected
                                    || encoded.length() > (PigmentMirrorIpcCodec.MAX_FRAME + 2) / 3 * 4)
                                throw new IllegalArgumentException("Mirror outside owned ready epoch");
                            frame = Base64.decode(encoded, Base64.NO_WRAP);
                            var mirror = PigmentMirrorIpcCodec.decode(frame);
                            if (!mirror.pair().toString().equals(pairing) || !mirror.epoch().equals(transportEpoch))
                                throw new IllegalArgumentException("Foreign pigment mirror");
                            BridgeIpcDispatcher.getInstance().observePigmentMirror(mirror);
                        } catch (IOException | IllegalArgumentException invalid) {
                            log("PIGMENT MIRROR IPC refused; values logged=false.");
                        } finally { wipe(frame); }
                    } else if (line.startsWith(ClockFaceObservationCodec.PREFIX)) {
                        byte[] frame = null;
                        try {
                            String encoded = line.substring(ClockFaceObservationCodec.PREFIX.length());
                            if (!ready || encoded.length() > (ClockFaceObservationCodec.MAX_FRAME + 2) / 3 * 4) {
                                throw new IllegalArgumentException("Face observation outside ready epoch");
                            }
                            frame = Base64.decode(encoded, Base64.NO_WRAP);
                            var observation = ClockFaceObservationCodec.decode(frame);
                            if (!observation.pair().toString().equals(pairing)
                                    || !observation.epoch().equals(transportEpoch)) {
                                throw new IllegalArgumentException("Foreign face observation");
                            }
                            BridgeIpcDispatcher.getInstance().observeClockFaces(observation);
                            log("OPERATIONAL native face observation: faces=" + observation.faces().size()
                                    + " complete=" + observation.complete() + " observedAt=" + observation.observedAt());
                        } catch (IOException | IllegalArgumentException invalid) {
                            log("OPERATIONAL face observation refused; payload logged=false.");
                        } finally { wipe(frame); }
                    } else if (line.startsWith(BridgeCommandCodec.STATUS_PREFIX)) {
                        byte[] statusFrame = null;
                        try {
                            String encoded = line.substring(BridgeCommandCodec.STATUS_PREFIX.length());
                            if (encoded.length() > 128) throw new IllegalArgumentException();
                            statusFrame = Base64.decode(encoded, Base64.NO_WRAP);
                            operationStatus(BridgeCommandCodec.decodeStatus(statusFrame));
                        } catch (IllegalArgumentException invalid) {
                            log("OPERATIONAL request status rejected; values logged=false.");
                        } finally { wipe(statusFrame); }
                    } else if (line.startsWith("BRIDGE_TRANSPORT_V1:READY:")) {
                        try {
                            transportEpoch = java.util.UUID.fromString(line.substring("BRIDGE_TRANSPORT_V1:READY:".length()));
                            ready = true;
                            failures = 0;
                            publishState(getString(R.string.watch_connected), true);
                            syncWatchConnectivityAllowlist(this, pairing);
                            // Inbox replay runs once in health.handleHealthPeerIdentity() once the
                            // peer Class-A key is bound, avoiding duplicate replay storms on connect.
                            refreshCounterparts();
                            sendCommand("REQUEST_DEVICE_ABOUT", java.util.UUID.randomUUID(), transportEpoch);
                            sendCommand(WatchAppCatalogCodec.COMMAND_REFRESH, java.util.UUID.randomUUID(), transportEpoch);
                            sendCommand(WatchAccountsInfoCodec.COMMAND_REFRESH, java.util.UUID.randomUUID(), transportEpoch);
                            if (!initialWifiRequested) {
                                if (shouldAutoSyncInitialWifi(rootClockTransport,
                                        BridgeWifiCredentialStore.hasSavedCredentials(this))) {
                                    initialWifiRequested = sendCommand(WifiNetworkSyncCodec.COMMAND,
                                            java.util.UUID.randomUUID(), transportEpoch);
                                    log("WIFI initial synchronization queued=" + initialWifiRequested
                                            + "; Watch network application unconfirmed.");
                                } else {
                                    log("WIFI initial synchronization skipped (no saved Wi-Fi credentials).");
                                }
                            }
                        } catch (IllegalArgumentException invalid) {
                            publishState(getString(R.string.invalid_transport_state), false);
                        }
                    } else if (line.equals("BRIDGE_TRANSPORT_V1:DOWN")) {
                        ready = false;
                        publishState(getString(R.string.reconnecting), false);
                        log("OPERATIONAL transport disconnected; application commands paused.");
                    } else if (line.startsWith("ACTIVATION-CHALLENGE-V1:") || line.startsWith("ACTIVATION-ALERT-V1:")) {
                        log("OPERATIONAL unexpected setup/activation event; stopping without new pairing.");
                        writeLine("STOP");
                    } else if (line.startsWith(SHARED_HCI_UNAVAILABLE)) {
                        rootSharedHciUnavailable = sharedHciReason(line);
                        log("OPERATIONAL shared HCI unavailable: " + rootSharedHciUnavailable
                                + "; exclusive mode requires Bluetooth OFF.");
                    } else {
                        log(line);
                    }
                }
            }
            int exit = process.waitFor();
            if (rootShared && exit == SHARED_HCI_EXIT_UNAVAILABLE && rootSharedHciUnavailable == null) {
                rootSharedHciUnavailable = "probe refused";
            }
            log("OPERATIONAL SERVICE root exited=" + exit + "; setup success inferred=false.");
            retry = !stopping && !(rootShared && rootSharedHciUnavailable != null);
        } catch (Exception error) {
            log("OPERATIONAL SERVICE error: " + error.getClass().getSimpleName() + ": " + safeMessage(error));
            // The shared host may refuse before reading its input, so the credential write fails.
            if (rootShared && process != null && sharedHostRefused(process)) {
                if (rootSharedHciUnavailable == null) rootSharedHciUnavailable = "probe refused";
                log("OPERATIONAL shared HCI unavailable; exclusive mode requires Bluetooth OFF.");
            }
            // Configuration/Keystore/pair validation errors require explicit user correction;
            // only an already started transport (or transient boot-time BT state transition) retries.
            retry = !stopping && ((process != null && !(rootShared && rootSharedHciUnavailable != null))
                    || (transientBluetoothTransition && failures < 4));
        } finally {
            SharedHciAccess.closeQuietly(sharedHciFd);
            sharedHciFd = null;
            wipe(localIdentity); wipe(publicKeys); wipe(plaintext);
            if (rootProcess == process) {
                rootInput = null;
                rootProcess = null;
            }
            if (process != null && process.isAlive()) process.destroy();
            if (handoffMayBePrepared && handoff != null) {
                CarPlayBluetoothHandoffClient.Status released = handoff.resume();
                resumed = released.available && !released.prepared;
                log("OPERATIONAL CarPlay handoff released=" + resumed);
            }
            sessionRunning.set(false);
            publishState(getString(R.string.watch_disconnected), false);
            if (retry && (!handoffMayBePrepared || resumed)) {
                long delay = OperationalCommandPolicy.reconnectDelayMs(++failures);
                log("OPERATIONAL reconnect scheduled in " + delay + "ms; same pair only; previous IDS ready=" + ready);
                main.postDelayed(reconnect, delay);
            } else {
                main.post(() -> {
                    if (stopping) stopSelf();
                    else requestStop("session ended", false);
                });
            }
        }
    }

    @FunctionalInterface
    private interface FilesDirSaver {
        void save(java.nio.file.Path filesDir) throws IOException;
    }

    private boolean handleWatchAppSuiteBridgeLine(String line, boolean ready, String pairing) {
        if (line.startsWith(WatchAppCatalogCodec.BRIDGE_PREFIX)) {
            try {
                WatchAppCatalogCodec.Snapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAppCatalogCodec.BRIDGE_PREFIX.length()),
                        ready, pairing, "Watch apps",
                        WatchAppCatalogCodec::decodeJson,
                        WatchAppCatalogCodec.Snapshot::pair,
                        WatchAppCatalogCodec.Snapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchApps(snapshot);
                saveWatchAppSuiteCache("Watch apps", filesDir -> WatchAppCatalogStore.save(filesDir, snapshot));
                log("OPERATIONAL Watch apps catalog: rev=" + snapshot.revision()
                        + " installed=" + snapshot.installed().size()
                        + " availableSystem=" + snapshot.availableSystem().size()
                        + " complete=" + snapshot.complete() + "; names logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch apps IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchStorageCodec.BRIDGE_PREFIX)) {
            try {
                WatchStorageCodec.Snapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchStorageCodec.BRIDGE_PREFIX.length()),
                        ready, pairing, "Watch storage",
                        WatchStorageCodec::decodeJson,
                        WatchStorageCodec.Snapshot::pair,
                        WatchStorageCodec.Snapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchStorage(snapshot);
                saveWatchAppSuiteCache("Watch storage", filesDir -> WatchStorageStore.save(filesDir, snapshot));
                log("OPERATIONAL Watch storage usage: rev=" + snapshot.revision()
                        + " apps=" + snapshot.apps().size()
                        + " categories=" + snapshot.categories().size() + "; names logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch storage IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchAccountsInfoCodec.BRIDGE_PREFIX)) {
            try {
                WatchAccountsInfoCodec.Snapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAccountsInfoCodec.BRIDGE_PREFIX.length()),
                        ready, pairing, "Watch accounts",
                        WatchAccountsInfoCodec::decodeJson,
                        WatchAccountsInfoCodec.Snapshot::pair,
                        WatchAccountsInfoCodec.Snapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchAccounts(snapshot);
                log("OPERATIONAL Watch accounts: rev=" + snapshot.revision()
                        + " accounts=" + snapshot.accounts().size()
                        + " hasDevice=" + snapshot.watchDevicePresent()
                        + " hasAnisette=" + snapshot.anisettePresent()
                        + "; values logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch accounts IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchAccountSyncCodec.BRIDGE_PREFIX)) {
            try {
                WatchAccountSyncCodec.SyncSnapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAccountSyncCodec.BRIDGE_PREFIX.length()),
                        ready, pairing, "Watch account sync",
                        WatchAccountSyncCodec::decodeJson,
                        WatchAccountSyncCodec.SyncSnapshot::pair,
                        WatchAccountSyncCodec.SyncSnapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchAccountSync(snapshot);
                String summary = formatWatchAccountSyncLog(snapshot);
                log("OPERATIONAL Watch account sync: " + summary);
                try {
                    if (snapshot.state() == WatchAccountSyncCodec.SyncState.FAILED
                            || snapshot.lastErrorReason() != null) {
                        android.util.Log.w("WatchAccountSync", summary);
                    } else if (snapshot.state() == WatchAccountSyncCodec.SyncState.SYNCED
                            || snapshot.state() == WatchAccountSyncCodec.SyncState.PROMPT_PENDING) {
                        android.util.Log.i("WatchAccountSync", summary);
                    }
                } catch (RuntimeException ignored) {
                }
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch account sync IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX)) {
            try {
                WatchAppInstallCodec.InstallSnapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAppInstallCodec.BRIDGE_INSTALL_PREFIX.length()),
                        ready, pairing, "Watch app install",
                        WatchAppInstallCodec::decodeInstallJson,
                        WatchAppInstallCodec.InstallSnapshot::pair,
                        WatchAppInstallCodec.InstallSnapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchAppInstall(snapshot);
                log("OPERATIONAL Watch app install: rev=" + snapshot.revision()
                        + " state=" + snapshot.state()
                        + " udidStatus=" + snapshot.profileUdidStatus()
                        + "; names/bundleId logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch app install IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX)) {
            try {
                WatchAppInstallCodec.ProfilesSnapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAppInstallCodec.BRIDGE_PROFILES_PREFIX.length()),
                        ready, pairing, "Watch profiles",
                        WatchAppInstallCodec::decodeProfilesJson,
                        WatchAppInstallCodec.ProfilesSnapshot::pair,
                        WatchAppInstallCodec.ProfilesSnapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchProfiles(snapshot);
                log("OPERATIONAL Watch profiles: rev=" + snapshot.revision()
                        + " count=" + snapshot.profiles().size()
                        + "; names/UUIDs logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch profiles IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchConnectivityCodec.BRIDGE_STATE_PREFIX)) {
            try {
                WatchConnectivityCodec.LiveState state = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchConnectivityCodec.BRIDGE_STATE_PREFIX.length()),
                        ready, pairing, "WatchConnectivity state",
                        WatchConnectivityCodec::decodeStateJson,
                        WatchConnectivityCodec.LiveState::pair,
                        WatchConnectivityCodec.LiveState::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchConnectivity(state);
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL WatchConnectivity state IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX)) {
            try {
                WatchConnectivityCodec.Event event = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchConnectivityCodec.BRIDGE_EVENT_PREFIX.length()),
                        ready, pairing, "WatchConnectivity event",
                        WatchConnectivityCodec::decodeEventJson,
                        WatchConnectivityCodec.Event::pair,
                        WatchConnectivityCodec.Event::epoch);
                BridgeIpcDispatcher.getInstance().dispatchWatchConnectivityEvent(event);
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL WatchConnectivity event IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchAppPreferencesCodec.BRIDGE_PREFIX)) {
            try {
                WatchAppPreferencesCodec.Snapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchAppPreferencesCodec.BRIDGE_PREFIX.length()),
                        ready, pairing, "Watch app preferences",
                        WatchAppPreferencesCodec::decodeJson,
                        WatchAppPreferencesCodec.Snapshot::pair,
                        WatchAppPreferencesCodec.Snapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchAppPreferences(snapshot);
                saveWatchAppSuiteCache("Watch app preferences",
                        filesDir -> WatchAppPreferencesStore.save(filesDir, snapshot));
                log("OPERATIONAL Watch app preferences: rev=" + snapshot.revision()
                        + " icons=" + snapshot.iconPositions().nodes().size()
                        + " favorites=" + snapshot.favorites().bundleIds().size()
                        + " appStoreReady=" + snapshot.appStore().activeDsidPresent()
                        + "; values logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch app preferences IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX)) {
            try {
                WatchWalletSyncCodec.WalletSnapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchWalletSyncCodec.BRIDGE_WALLET_PREFIX.length()),
                        ready, pairing, "Watch wallet",
                        WatchWalletSyncCodec::decodeWalletJson,
                        WatchWalletSyncCodec.WalletSnapshot::pair,
                        WatchWalletSyncCodec.WalletSnapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchWallet(snapshot);
                log("OPERATIONAL Watch wallet: rev=" + snapshot.revision()
                        + " phase=" + snapshot.syncPhase()
                        + " reconciled=" + snapshot.reconciled()
                        + " passes=" + snapshot.passCount()
                        + "; pass contents logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch wallet IPC rejected; values logged=false.");
            }
            return true;
        }
        if (line.startsWith(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX)) {
            try {
                WatchWalletSyncCodec.ReadinessSnapshot snapshot = decodeReadyWatchAppSuiteLine(
                        line.substring(WatchWalletSyncCodec.BRIDGE_READINESS_PREFIX.length()),
                        ready, pairing, "Watch readiness",
                        WatchWalletSyncCodec::decodeLiveReadinessJson,
                        WatchWalletSyncCodec.ReadinessSnapshot::pair,
                        WatchWalletSyncCodec.ReadinessSnapshot::epoch);
                BridgeIpcDispatcher.getInstance().observeWatchReadinessLive(snapshot);
                log("OPERATIONAL Watch readiness: rev=" + snapshot.revision()
                        + " passcodeKnown=" + snapshot.passcodeKnown()
                        + " proxyAck=" + snapshot.proxyAnnouncementAcknowledged()
                        + " activeFlows=" + snapshot.activeRelayFlows()
                        + "; values logged=false.");
            } catch (IllegalArgumentException invalid) {
                log("OPERATIONAL Watch readiness IPC rejected; values logged=false.");
            }
            return true;
        }
        return false;
    }

    private <T> T decodeReadyWatchAppSuiteLine(
            String payload,
            boolean ready,
            String pairing,
            String label,
            java.util.function.Function<String, T> decoder,
            java.util.function.Function<T, java.util.UUID> pairExtractor,
            java.util.function.Function<T, java.util.UUID> epochExtractor) {
        if (!ready || active != this || !connected || transportEpoch == null || pairing == null) {
            throw new IllegalArgumentException(label + " outside ready epoch");
        }
        T decoded = decoder.apply(payload);
        if (!pairExtractor.apply(decoded).toString().equals(pairing)
                || !epochExtractor.apply(decoded).equals(transportEpoch)) {
            throw new IllegalArgumentException("Foreign " + label);
        }
        return decoded;
    }

    private void saveWatchAppSuiteCache(String label, FilesDirSaver saver) {
        java.io.File filesDir = getFilesDir();
        if (filesDir != null) {
            try {
                saver.save(filesDir.toPath());
            } catch (IOException diskError) {
                log("OPERATIONAL " + label + " cache write unavailable; live state retained; values logged=false.");
            }
        }
    }

    private static final String SHARED_HCI_UNAVAILABLE = "SHARED_HCI_UNAVAILABLE:";
    /** Mirrors {@code RootBluetoothSharedHost.EXIT_SHARED_UNAVAILABLE} in the hal module. */
    private static final int SHARED_HCI_EXIT_UNAVAILABLE = 4;

    private static String sharedHciReason(String line) {
        String reason = line.substring(SHARED_HCI_UNAVAILABLE.length()).trim();
        int facts = reason.indexOf(';');
        return facts > 0 ? reason.substring(0, facts) : reason;
    }

    private static boolean sharedHostRefused(Process process) {
        try {
            return process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
                    && process.exitValue() == SHARED_HCI_EXIT_UNAVAILABLE;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void writeEncoded(String prefix, byte[] bytes) throws IOException {
        byte[] encoded = Base64.encode(bytes, Base64.NO_WRAP);
        try {
            BufferedWriter input = rootInput;
            if (input == null) throw new IOException("Root stdin unavailable");
            synchronized (input) {
                input.write(prefix);
                for (byte value : encoded) input.write(value & 0xff);
                input.write('\n');
                input.flush();
            }
        } finally { wipe(encoded); }
    }

    private void writeLine(String line) throws IOException {
        BufferedWriter input = rootInput;
        if (input == null) throw new IOException("Root stdin unavailable");
        synchronized (input) { input.write(line); input.write('\n'); input.flush(); }
    }

    private void handleApplicationEvent(String encoded) {
        byte[] bytes = null;
        try {
            if (encoded.length() > ((BridgeApplicationEventCodec.MAX_FRAME + 2) / 3) * 4) throw new IllegalArgumentException();
            bytes = Base64.decode(encoded, Base64.NO_WRAP);
            try (BridgeApplicationEventCodec.Event event = BridgeApplicationEventCodec.decode(bytes)) {
                if (NowPlayingCodec.TOPIC.equals(event.topic)) {
                    if (event.protobufType == 1 && !event.response && active == this && connected && nowPlaying != null) {
                        byte[] control = event.payload();
                        try { nowPlaying.control(control); } finally { wipe(control); }
                    }
                    return;
                }
                if (NativeAutoUnlockWire.topic(event.topic)) {
                    receiveUnlockEvent(event);
                    return;
                }
                // Use the owned child's current context, never the unscoped durable NPS cache.
                if (active == this && connected && sessionPairing != null && transportEpoch != null) {
                    BridgeIpcDispatcher.getInstance().observeNativePreferences(event,
                            java.util.UUID.fromString(sessionPairing), transportEpoch, System.currentTimeMillis());
                }
                if (CallRelayCodec.TOPIC.equals(event.topic) && !event.response
                        && (event.protobufType == 0 || event.protobufType == CallRelayCodec.MEDIA_PREPARED_DIAL)
                        && active == this && connected && transportEpoch != null) {
                    var epoch = transportEpoch;
                    byte[] control = event.payload();
                    try {
                        if (CallRelayCodec.control(control).type() == 2) {
                            BridgeOutgoingCalls.place(this, control, epoch,
                                    event.protobufType == CallRelayCodec.MEDIA_PREPARED_DIAL);
                        } else if (event.protobufType == 0 && BridgeInCallService.enabled(this)) {
                            BridgeInCallService.control(control, epoch);
                        }
                    } finally { wipe(control); }
                }
                if (IdsApplicationRoute.isSmsTopic(event.topic)
                        && event.protobufType == NativeSmsOutgoingCodec.REQUEST_EVENT && !event.response
                        && active == this && connected && transportEpoch != null) {
                    byte[] request = event.payload();
                    try { smsSender.receive(request); } finally { wipe(request); }
                }
                BridgeIpcDispatcher.getInstance().dispatchApplicationMessage(event);
                log("APPLICATION IPC RX: topic=" + event.topic + " type=" + event.protobufType
                        + " response=" + event.response + " bytes=" + event.payloadLength() + "; payload logged=false.");
            }
        } catch (IllegalArgumentException malformed) {
            log("APPLICATION IPC RX rejected; payload logged=false.");
        } finally { wipe(bytes); }
    }

    private void receiveUnlockEvent(BridgeApplicationEventCodec.Event event) {
        var epoch = transportEpoch;
        if (active != this || !connected || stopping || epoch == null) return;
        byte[] payload = event.payload(), plain = null, peer = null;
        try {
            if (NativeAutoUnlockEnvelope.TOPIC.equals(event.topic)) {
                HealthDataEventCodec.requireEncryptedDictionary(payload);
                peer = health.savedHealthPeerKey();
                plain = identityStore.decryptHealthData(payload, peer);
                NativeAutoUnlockWire.requirePayload(event.protobufType, plain);
            }
            var copy = new BridgeApplicationEventCodec.Event(event.topic, event.protobufType, event.response,
                    plain == null ? payload : plain);
            main.post(() -> {
                try (copy) {
                    if (!connected || stopping || !epoch.equals(transportEpoch)) return;
                    if (unlockKeyPreflight != null) unlockKeyPreflight.receive(copy);
                    if (bluetoothUnlock != null) bluetoothUnlock.application(copy);
                    if (phoneUnlocksWatch != null) phoneUnlocksWatch.receive(copy);
                }
            });
        } catch (Exception invalid) {
            log("WATCH UNLOCK rejected inbound envelope");
        } finally { wipe(payload); wipe(plain); wipe(peer); }
    }

    /** Debug-only same-app hardware probe. It never emits a Watch result or claims native origin. */
    static void probePhonePing(int behavior, String token, long unixMs) {
        OperationalWatchService service = active;
        if (service == null) return;
        service.main.post(() -> {
            java.util.UUID epoch = service.transportEpoch;
            if (epoch == null || service.sessionPairing == null) return;
            try {
                var request = new FindMyPhoneIpcCodec.Request(epoch,
                        java.util.UUID.nameUUIDFromBytes(token.getBytes(StandardCharsets.UTF_8)).toString(), 1,
                        new FindMyLocalDeviceCodec.PlaySoundRequest(unixMs / 1000.0, behavior),
                        BridgeClock.elapsedRealtime() + 10_000);
                if (!service.phone.phonePingAllowed(request, service.rootInput)) return;
                String probePair = java.util.UUID.nameUUIDFromBytes(
                        ("PROBE:" + service.sessionPairing).getBytes(StandardCharsets.UTF_8)).toString();
                service.phone.executePhonePing(request, probePair, true);
            } catch (IllegalArgumentException malformed) { service.log("PHONE FIND local probe rejected."); }
        });
    }

    static boolean phonePingAvailable() {
        OperationalWatchService service = active;
        return service != null && !service.stopping && service.phone != null;
    }

    /** Main-looper only, through signature-protected Companion IPC; never starts HAL. */
    static boolean stopPhonePing() {
        OperationalWatchService service = active;
        if (service == null || service.phone == null) return false;
        service.phone.stop("Companion stop action");
        return !service.phone.active();
    }

    private void handleWatchAuthMaterialLine(String encoded, boolean ready, String pairing) {
        byte[] frame = null;
        WatchAnisetteMaterialIpcCodec.Material material = null;
        try {
            if (!ready || active != this || !connected || transportEpoch == null || pairing == null
                    || encoded.isEmpty()
                    || encoded.length() > ((WatchAnisetteMaterialIpcCodec.MAX_FRAME + 2) / 3) * 4) {
                throw new IllegalArgumentException("Watch auth material outside ready epoch");
            }
            frame = Base64.decode(encoded, Base64.NO_WRAP);
            material = WatchAnisetteMaterialIpcCodec.decode(frame);
            if (!material.pair().toString().equals(pairing)
                    || !material.epoch().equals(transportEpoch)) {
                throw new IllegalArgumentException("Foreign Watch auth material");
            }
            WatchAnisetteMaterialIpcCodec.Material owned = material;
            material = null;
            WatchAuthMaterialAwaiter.completeOrClose(
                    pendingAuthMaterial, pendingAuthMaterial, owned.requestId(), owned);
        } catch (IllegalArgumentException invalid) {
            log("OPERATIONAL Watch auth material IPC rejected; values logged=false.");
        } finally {
            wipe(frame);
            if (material != null) {
                material.close();
            }
        }
    }

    private void drainPendingAuthMaterial(String reason) {
        WatchAuthMaterialAwaiter.drainAndFailAll(pendingAuthMaterial, pendingAuthMaterial, reason);
    }

    static String authMaterialErrorCodeForStage(BridgeCommandCodec.Stage stage) {
        if (stage == null) {
            return "ANISETTE_FAILED";
        }
        return switch (stage) {
            case EXPIRED -> "ANISETTE_TIMEOUT";
            case REJECTED -> "ANISETTE_BUSY";
            default -> "ANISETTE_FAILED";
        };
    }

    private void operationStatus(BridgeCommandCodec.Status status) {
        if (status.stage() == BridgeCommandCodec.Stage.REJECTED
                || status.stage() == BridgeCommandCodec.Stage.EXPIRED
                || status.stage() == BridgeCommandCodec.Stage.FAILED
                || status.stage() == BridgeCommandCodec.Stage.UNKNOWN) {
            WatchAuthMaterialAwaiter.failPendingOrClose(
                    pendingAuthMaterial,
                    pendingAuthMaterial,
                    status.id(),
                    new IOException(authMaterialErrorCodeForStage(status.stage())));
        }
        main.post(() -> {
            if (!status.epoch().equals(transportEpoch)) return;
            if (unlockKeyPreflight != null) unlockKeyPreflight.receipt(status);
            if (bluetoothUnlock != null) bluetoothUnlock.receipt(status);
        });
        AppleWatchNotificationListenerService.operationStatus(status);
        BridgeIpcDispatcher.getInstance().dispatchOperationStatus(status);
        log("OPERATIONAL REQUEST: id=" + status.id() + " stage=" + status.stage()
                + "; Watch-local effect not inferred.");
    }

    private void requestStop(String source) {
        requestStop(source, true);
    }

    private void requestStop(String source, boolean clearOwnerPreference) {
        if (stopping) return;
        stopping = true;
        main.removeCallbacks(reconnect);
        if (clearOwnerPreference) {
            getSharedPreferences("watch_operating_mode", MODE_PRIVATE).edit()
                    .putBoolean("operational_service_enabled", false).commit();
        }
        log("OPERATIONAL SERVICE stop requested: " + source
                + "; pair retained; autoResumeCleared=" + clearOwnerPreference + ".");
        publishState(getString(R.string.disconnecting), false);
        if (rootProcess == null) {
            if (!sessionRunning.get()) stopSelf();
            return;
        }
        // Do not queue STOP behind normal application commands.
        new Thread(() -> {
            try { writeLine("STOP"); }
            catch (IOException error) { log("OPERATIONAL STOP write failed; closing root process."); }
        }, "watch-service-stop").start();
        main.postDelayed(() -> {
            Process process = rootProcess;
            if (process != null && process.isAlive()) process.destroy();
        }, 10_000);
    }

    @Override public void onDestroy() {
        // System kills, app updates, and shutdowns must preserve owner auto-resume preference;
        // explicit owner/notification stops already cleared it before onDestroy().
        drainPendingAuthMaterial("WATCH_NOT_CONNECTED");
        requestStop("service destroyed", false);
        BridgeIpcDispatcher.getInstance().removeNotificationSettingsListener(notificationSettingsListener);
        BridgeIpcDispatcher.getInstance().removeWatchSettingsListener(watchSettingsListener);
        synchronized (appliedWatchSettingTimestamps) {
            appliedWatchSettingTimestamps.clear();
        }
        sessionProductType = null;
        try { unregisterReceiver(commandReceiver); } catch (IllegalArgumentException ignored) { }
        main.removeCallbacks(reconnect);
        main.removeCallbacks(readySync);
        commandExecutor.shutdownNow();
        if (nowPlaying != null) nowPlaying.close();
        if (phoneUnlocksWatch != null) {
            phoneUnlocksWatch.close();
            phoneUnlocksWatch = null;
            phoneUnlocksWatchPair = null;
        }
        health.close();
        sms.close();
        smsSender.close();
        callHistory.close();
        contacts.close();
        calendar.close();
        clocks.close();
        if (phone != null) phone.close();
        sessionExecutor.shutdown();
        if (active == this) active = null;
        CompanionSessionState.connection("DISCONNECTED");
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void log(String line) {
        String entry = BridgeJournal.entry(line);
        try { BridgeJournal.append(this, entry); }
        catch (IOException error) { android.util.Log.e("WatchBridge", "Journal write failed"); }
        if (BridgeJournal.isHighFrequencyNoise(entry)) return;
        CompanionSessionState.log(entry);
        // No Activity reference is retained by the service.
        sendBroadcast(new Intent(UI_EVENT).setPackage(getPackageName()).putExtra("entry", entry)
                .putExtra("running", !stopping).putExtra("connected", connected));
    }
    static String formatWatchAccountSyncLog(WatchAccountSyncCodec.SyncSnapshot snapshot) {
        java.util.Objects.requireNonNull(snapshot, "snapshot");
        StringBuilder out = new StringBuilder(128);
        out.append("rev=").append(snapshot.revision())
                .append(" state=").append(snapshot.state());
        if (snapshot.lastOperation() != null) {
            out.append(" op=").append(snapshot.lastOperation());
        }
        if (snapshot.lastErrorReason() != null) {
            out.append(" error=").append(snapshot.lastErrorReason());
        }
        if (snapshot.lastErrorDomain() != null) {
            out.append(" domain=").append(snapshot.lastErrorDomain());
        }
        if (snapshot.lastErrorCode() != null) {
            out.append(" code=").append(snapshot.lastErrorCode());
        }
        if (snapshot.lastErrorChain() != null) {
            out.append(" underlying=").append(snapshot.lastErrorChain());
        }
        out.append("; values logged=false.");
        return out.toString();
    }

    private static String text(Intent intent, String key, String fallback) {
        String value = intent.getStringExtra(key);
        return value == null ? fallback : value;
    }
    private static String shellQuote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private String safeMessage(Throwable error) { return error.getMessage() == null ? getString(R.string.no_message) : error.getMessage(); }
    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }

    @Override public Context context() { return this; }
    @Override public Handler handler() { return main; }
    @Override public java.util.concurrent.Executor commands() { return commandExecutor; }
    @Override public boolean stopping() { return stopping; }
    @Override public boolean connected() { return connected; }
    @Override public java.util.UUID epoch() { return transportEpoch; }
    @Override public String pairing() { return sessionPairing; }
    @Override public BufferedWriter input() { return rootInput; }
    @Override public BridgeIdentityStore identities() { return identityStore; }
}
