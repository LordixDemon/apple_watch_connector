package dev.applewatchandroid.bridge;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Base64;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/** Typed, signature-protected Companion IPC. Binding never starts a HAL or a new pair. */
public final class CompanionBridgeService extends Service implements BridgeIpcDispatcher.OnDeviceStateListener,
        BridgeIpcDispatcher.OnOperationStatusListener, BridgeIpcDispatcher.OnPhoneFindStateListener,
        BridgeIpcDispatcher.OnWatchSettingsListener, BridgeIpcDispatcher.OnClockFacesListener,
        BridgeIpcDispatcher.OnPigmentPreferencesListener, BridgeIpcDispatcher.OnMonogramPreferencesListener,
        BridgeIpcDispatcher.OnHealthSummaryListener, BridgeIpcDispatcher.OnWatchDevicePropertiesListener,
        BridgeIpcDispatcher.OnSysdiagnoseInventoryListener, BridgeIpcDispatcher.OnWatchAppsListener,
        BridgeIpcDispatcher.OnWatchStorageListener, BridgeIpcDispatcher.OnWatchAppPreferencesListener,
        BridgeIpcDispatcher.OnWatchAppInstallListener, BridgeIpcDispatcher.OnWatchProfilesListener,
        BridgeIpcDispatcher.OnWatchConnectivityListener {
    private static final String COMPANION = "dev.applewatchandroid.companion.apple_watch_companion";
    private static final int SUBSCRIBE = 1, GET_STATE = 2, COMMAND = 3;
    private static final int RESPONSE = 101, STATE = 102;
    private static final int MAX_BULK_DIRECT_WATCH_SYNCS = 16;
    private static final String DEFAULT_TEST_SECTION_DISPLAY_NAME = "Watch Companion";
    private static final String DEFAULT_TEST_TITLE = "Test Notification";
    private static final String DEFAULT_TEST_MESSAGE = "Sent from Android";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService iconExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "watch-companion-icons");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService appInstallFinishExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "watch-app-install-finish");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<IBinder, Client> clients = new HashMap<>();
    private Messenger endpoint;
    private NativeFaceTransferDispatcher faceTransfers;
    private WatchAppTransferDispatcher appTransfers;
    private volatile boolean destroyed;
    private final Runnable sessionListener = this::publishState;

    private final class Client {
        final Messenger messenger;
        final IBinder.DeathRecipient death;
        Client(Messenger messenger) {
            this.messenger = messenger;
            death = () -> main.post(() -> remove(messenger.getBinder()));
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        faceTransfers = new NativeFaceTransferDispatcher(this);
        appTransfers = new WatchAppTransferDispatcher(this);
        CompanionSessionState.add(sessionListener);
        CompanionSessionState.refreshIdentity(this);
        endpoint = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override public void handleMessage(Message message) { handleRequest(message); }
        });
        BridgeIpcDispatcher.getInstance().addStateListener(this);
        BridgeIpcDispatcher.getInstance().addOperationListener(this);
        BridgeIpcDispatcher.getInstance().addPhoneFindListener(this);
        BridgeIpcDispatcher.getInstance().addWatchSettingsListener(this);
        BridgeIpcDispatcher.getInstance().addClockFacesListener(this);
        BridgeIpcDispatcher.getInstance().addPigmentPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().addMonogramPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().addHealthSummaryListener(this);
        BridgeIpcDispatcher.getInstance().addWatchDevicePropertiesListener(this);
        BridgeIpcDispatcher.getInstance().addSysdiagnoseInventoryListener(this);
        BridgeIpcDispatcher.getInstance().addWatchAppsListener(this);
        BridgeIpcDispatcher.getInstance().addWatchStorageListener(this);
        BridgeIpcDispatcher.getInstance().addWatchAppPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().addWatchAppInstallListener(this);
        BridgeIpcDispatcher.getInstance().addWatchProfilesListener(this);
        BridgeIpcDispatcher.getInstance().addWatchConnectivityListener(this);
    }

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    private boolean authorized(int uid) {
        String[] packages = getPackageManager().getPackagesForUid(uid);
        return packages != null && Arrays.asList(packages).contains(COMPANION)
                && getPackageManager().checkSignatures(uid, getApplicationInfo().uid)
                == PackageManager.SIGNATURE_MATCH;
    }

    private void handleRequest(Message message) {
        if (!authorized(message.sendingUid) || message.replyTo == null) return;
        String requestId = null;
        try {
            Bundle data = message.getData();
            if (data.getInt("version") != 1) throw new IllegalArgumentException("Unsupported IPC version");
            requestId = data.getString("requestId");
            if (requestId == null || !UUID.fromString(requestId).toString().equals(requestId)) {
                throw new IllegalArgumentException("Invalid request identifier");
            }
            if (message.what == SUBSCRIBE) {
                IBinder binder = message.replyTo.getBinder();
                if (!clients.containsKey(binder)) {
                    if (clients.size() >= 4) throw new IllegalStateException("Client limit reached");
                    Client client = new Client(message.replyTo);
                    binder.linkToDeath(client.death, 0);
                    clients.put(binder, client);
                }
                reply(message.replyTo, RESPONSE, response(requestId, "SUBSCRIBED"));
                reply(message.replyTo, STATE, state());
                android.util.Log.i("WatchBridgeIpc", "SUBSCRIBED authorized Companion; connected="
                        + BridgeIpcDispatcher.getInstance().isConnected());
            } else if (message.what == GET_STATE) {
                Bundle result = state();
                result.putString("requestId", requestId);
                result.putString("status", "OBSERVED");
                reply(message.replyTo, RESPONSE, result);
            } else if (message.what == COMMAND) {
                String method = data.getString("method");
                if ("setNotificationRelay".equals(method)) {
                    handleSetNotificationRelay(data, requestId, message.replyTo);
                    return;
                }
                if ("setWatchSetting".equals(method)) {
                    handleSetWatchSetting(data, requestId, message.replyTo);
                    return;
                }
                if ("listNotificationApps".equals(method)) {
                    handleListNotificationApps(requestId, message.replyTo);
                    return;
                }
                if ("getNotificationAppIcons".equals(method)) {
                    handleGetNotificationAppIcons(data, requestId, message.replyTo);
                    return;
                }
                if ("notificationDiagnostics".equals(method)) {
                    handleNotificationDiagnostics(requestId, message.replyTo);
                    return;
                }
                if ("retryPendingNotifications".equals(method)) {
                    AppleWatchNotificationListenerService.retryPendingNow();
                    reply(message.replyTo, RESPONSE, response(requestId, "QUEUED"));
                    return;
                }
                if (handleConnectionCommand(method, data, requestId, message.replyTo)) return;
                Bundle clockResult = handleClockCommand(method, data, requestId);
                if (clockResult != null) { reply(message.replyTo, RESPONSE, clockResult); return; }
                Bundle transfer = faceTransfers.handle(method, data, requestId);
                if (transfer != null) { reply(message.replyTo, RESPONSE, transfer); return; }
                if ("finishWatchAppUpload".equals(method)) {
                    handleFinishWatchAppUpload(data, requestId, message.replyTo);
                    return;
                }
                Bundle appTransfer = appTransfers.handleSync(method, data, requestId);
                if (appTransfer != null) { reply(message.replyTo, RESPONSE, appTransfer); return; }
                if ("getWatchAppInstallState".equals(method)) {
                    handleGetWatchAppInstallState(requestId, message.replyTo);
                    return;
                }
                if ("getWatchProfiles".equals(method)) {
                    handleGetWatchProfiles(requestId, message.replyTo);
                    return;
                }
                if ("getWatchConnectivityState".equals(method)) {
                    handleGetWatchConnectivityState(requestId, message.replyTo);
                    return;
                }
                if ("approveWatchConnectivityPlugin".equals(method)) {
                    handleApproveWatchConnectivityPlugin(data, requestId, message.replyTo);
                    return;
                }
                if ("revokeWatchConnectivityPlugin".equals(method)) {
                    handleRevokeWatchConnectivityPlugin(data, requestId, message.replyTo);
                    return;
                }
                if ("stopPhonePing".equals(method)) {
                    reply(message.replyTo, RESPONSE, response(requestId,
                            OperationalWatchService.stopPhonePing() ? "STOPPED" : "UNAVAILABLE"));
                    return;
                }
                if ("saveWifiCredentials".equals(method)) {
                    handleSaveWifiCredentials(data, requestId, message.replyTo);
                    return;
                }
                if ("readSoftwareUpdateTerms".equals(method)) {
                    handleReadSoftwareUpdateTerms(data, requestId, message.replyTo);
                    return;
                }
                if ("getWatchApps".equals(method)) {
                    handleGetWatchApps(requestId, message.replyTo);
                    return;
                }
                if ("getWatchStorage".equals(method)) {
                    handleGetWatchStorage(requestId, message.replyTo);
                    return;
                }
                if ("getWatchAppPreferences".equals(method)) {
                    handleGetWatchAppPreferences(requestId, message.replyTo);
                    return;
                }
                if ("setHealthConnectExport".equals(method)) {
                    if (!(data.get("value") instanceof Boolean)) throw new IllegalArgumentException("Missing export value");
                    boolean saved = HealthConnectExport.setEnabled(this, data.getBoolean("value"));
                    reply(message.replyTo, RESPONSE, response(requestId, saved ? "STORED" : "UNAVAILABLE"));
                    return;
                }
                if ("retryHealthConnectExport".equals(method)) {
                    boolean ready = HealthConnectExport.canExport(this);
                    if (ready) HealthConnectExport.permissionsChanged(this);
                    reply(message.replyTo, RESPONSE, response(requestId, ready ? "QUEUED" : "UNAVAILABLE"));
                    return;
                }
                if ("backfillHealthHistory".equals(method)) {
                    reply(message.replyTo, RESPONSE, response(requestId,
                            OperationalWatchService.backfillHealthHistory().name()));
                    return;
                }
                if ("pullHealth".equals(method)) {
                    var pullStatus = OperationalWatchService.pullHealth();
                    reply(message.replyTo, RESPONSE, response(requestId, pullStatus.name()));
                    return;
                }
                if ("startLiveHeartRate".equals(method)) {
                    reply(message.replyTo, RESPONSE, response(requestId,
                            OperationalWatchService.startLiveHeartRate() ? "STARTED" : "UNAVAILABLE"));
                    return;
                }
                if ("stopLiveHeartRate".equals(method)) {
                    OperationalWatchService.stopLiveHeartRate();
                    reply(message.replyTo, RESPONSE, response(requestId, "STOPPED"));
                    return;
                }
                if ("triggerHeartRateMeasurement".equals(method)) {
                    reply(message.replyTo, RESPONSE, response(requestId,
                            OperationalWatchService.triggerHeartRateMeasurement() ? "SENT" : "UNAVAILABLE"));
                    return;
                }
                if ("getContactsStatus".equals(method) || "setContactsEnabled".equals(method)
                        || "syncContacts".equals(method)) {
                    if ("setContactsEnabled".equals(method)) AndroidContactsSync.enabled(this, data.getBoolean("value", false));
                    if (!"getContactsStatus".equals(method)) OperationalWatchService.refreshContacts();
                    Bundle result = AndroidContactsSync.status(this);
                    result.putString("featureStatus", result.getString("status"));
                    result.putAll(response(requestId, "OK"));
                    reply(message.replyTo, RESPONSE, result);
                    return;
                }
                if ("getCallHistoryStatus".equals(method) || "setCallHistoryEnabled".equals(method)
                        || "syncCallHistory".equals(method)) {
                    if ("setCallHistoryEnabled".equals(method)) AndroidCallHistorySync.enabled(this, data.getBoolean("value", false));
                    if (!"getCallHistoryStatus".equals(method)) OperationalWatchService.refreshCallHistory();
                    Bundle result = AndroidCallHistorySync.status(this);
                    result.putString("featureStatus", result.getString("status"));
                    result.putAll(response(requestId, "OK"));
                    reply(message.replyTo, RESPONSE, result);
                    return;
                }
                if (java.util.Set.of("getSmsStatus", "setSmsSyncEnabled", "setSmsSendEnabled",
                        "setSmsReceivingNumber", "syncSms").contains(method)) {
                    switch (method) {
                        case "setSmsSyncEnabled" -> AndroidSmsSync.enabled(this, data.getBoolean("value", false));
                        case "setSmsSendEnabled" -> AndroidSmsSender.enabled(this, data.getBoolean("value", false));
                        case "setSmsReceivingNumber" -> AndroidSmsSync.receivingNumber(this, data.getString("number", ""));
                    }
                    if (!"getSmsStatus".equals(method)) OperationalWatchService.refreshSms();
                    Bundle result = AndroidSmsSync.status(this);
                    result.putString("featureStatus", result.getString("status"));
                    result.putAll(response(requestId, "OK"));
                    reply(message.replyTo, RESPONSE, result);
                    return;
                }
                if ("getCallsStatus".equals(method) || "setCallsEnabled".equals(method)) {
                    if ("setCallsEnabled".equals(method)) {
                        BridgeInCallService.enabled(this, data.getBoolean("value", false));
                        BridgeInCallService.transport(this, OperationalWatchService.readyEpoch());
                    }
                    Bundle result = response(requestId, "OK");
                    result.putBoolean("callsEnabled", BridgeInCallService.enabled(this));
                    result.putBoolean("callsAvailable", BridgeInCallService.available(this));
                    result.putBoolean("callPhoneGranted", checkSelfPermission(android.Manifest.permission.CALL_PHONE)
                            == PackageManager.PERMISSION_GRANTED);
                    reply(message.replyTo, RESPONSE, result);
                    return;
                }
                String command;
                UUID expectedCommandEpoch = null;
                String nativeFaceTarget = null;
                String testNotificationSectionId = null;
                if ("pingWatch".equals(method)) command = "PING_WATCH";
                else if ("refreshWatchState".equals(method)) command = "REQUEST_DEVICE_ABOUT";
                else if ("refreshFaceCollection".equals(method)) command = "REQUEST_FACE_COLLECTION";
                else if ("syncWifi".equals(method)) {
                    boolean savedInline = saveInlineWifiCredentialsIfProvided(data);
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || OperationalWatchService.readyEpoch() == null) {
                        reply(message.replyTo, RESPONSE, response(requestId,
                                savedInline ? "STORED" : "UNAVAILABLE"));
                        return;
                    }
                    command = WifiNetworkSyncCodec.COMMAND;
                }
                else if (java.util.Set.of("querySoftwareUpdate", "checkSoftwareUpdate",
                        "acceptSoftwareUpdateTerms", "downloadSoftwareUpdate", "installSoftwareUpdate").contains(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch()))
                        throw new IllegalArgumentException("Update session changed");
                    command = switch (method) {
                        case "querySoftwareUpdate" -> SoftwareUpdateSession.QUERY_COMMAND;
                        case "checkSoftwareUpdate" -> SoftwareUpdateSession.SCAN_COMMAND;
                        case "acceptSoftwareUpdateTerms" -> {
                            String build = text(data, "build", 32);
                            if (!SoftwareUpdateSession.validBuild(build)) throw new IllegalArgumentException("Invalid build");
                            yield SoftwareUpdateSession.TERMS_COMMAND + build;
                        }
                        case "downloadSoftwareUpdate" -> {
                            String build = text(data, "build", 32);
                            if (!SoftwareUpdateSession.validBuild(build)) throw new IllegalArgumentException("Invalid build");
                            yield SoftwareUpdateSession.DOWNLOAD_COMMAND + build;
                        }
                        default -> {
                            String build = text(data, "build", 32);
                            if (!SoftwareUpdateSession.validBuild(build)) throw new IllegalArgumentException("Invalid build");
                            yield SoftwareUpdateSession.INSTALL_COMMAND + build;
                        }
                    };
                }
                else if ("rebootWatch".equals(method)
                        || "listWatchSysdiagnose".equals(method)
                        || "collectWatchSysdiagnose".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch()))
                        throw new IllegalArgumentException("Watch session changed");
                    command = switch (method) {
                        case "rebootWatch" -> NativeWatchReboot.COMMAND;
                        case "listWatchSysdiagnose" -> SysdiagnoseArchiveInventory.COMMAND;
                        default -> SysdiagnoseCollection.COMMAND;
                    };
                }
                else if ("refreshWatchApps".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch apps session changed");
                    }
                    command = WatchAppCatalogCodec.COMMAND_REFRESH;
                }
                else if ("uninstallWatchApp".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    String bundleId = text(data, "bundleId", 255);
                    if (!AppSyncConduitCodec.validBundleId(bundleId)
                            || !BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch app uninstall session invalid");
                    }
                    WatchAppCatalogCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                            .watchApps(UUID.fromString(pair), expectedCommandEpoch);
                    if (live == null || !live.canUninstall(bundleId)) {
                        throw new IllegalArgumentException("Watch app is not confirmed removable");
                    }
                    command = WatchAppCatalogCodec.uninstallCommand(bundleId);
                }
                else if ("installSystemWatchApp".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    String bundleId = text(data, "bundleId", 255);
                    if (!AppSyncConduitCodec.validBundleId(bundleId)
                            || !BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("System Watch app install session invalid");
                    }
                    WatchAppCatalogCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                            .watchApps(UUID.fromString(pair), expectedCommandEpoch);
                    if (live == null || !live.canReinstall(bundleId)) {
                        throw new IllegalArgumentException("System Watch app is not confirmed installable");
                    }
                    command = WatchAppCatalogCodec.installSystemCommand(bundleId);
                }
                else if ("refreshWatchStorage".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch storage session changed");
                    }
                    command = WatchStorageCodec.COMMAND_REFRESH;
                }
                else if ("purgeWatchStorageCache".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    String bundleId = text(data, "bundleId", 255);
                    if (!AppSyncConduitCodec.validBundleId(bundleId)
                            || !BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch storage purge session invalid");
                    }
                    WatchStorageCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                            .watchStorage(UUID.fromString(pair), expectedCommandEpoch);
                    if (live == null || !live.canPurge(bundleId)) {
                        throw new IllegalArgumentException("Watch app cache is not confirmed purgeable");
                    }
                    command = WatchStorageCodec.purgeCommand(bundleId);
                }
                else if ("cancelWatchAppInstall".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch app install session changed");
                    }
                    command = WatchAppInstallCodec.COMMAND_CANCEL_INSTALL;
                }
                else if ("refreshWatchProfiles".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch profiles session changed");
                    }
                    command = WatchAppInstallCodec.COMMAND_REQUEST_PROFILES;
                }
                else if ("removeWatchProfile".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    String profileUuid = text(data, "profileUuid", 128);
                    if (!AppSyncConduitCodec.validProfileUuid(profileUuid)
                            || !BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch profile removal session invalid");
                    }
                    command = WatchAppInstallCodec.removeProfileCommand(profileUuid);
                }
                else if ("updateWatchAppPreferences".equals(method)) {
                    String pair = text(data, "pairId", 36);
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    String payloadJson = text(data, "payloadJson", WatchAppPreferencesCodec.MAX_COMMAND_JSON_BYTES);
                    if (!BridgeIpcDispatcher.getInstance().isConnected()
                            || !pair.equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())) {
                        throw new IllegalArgumentException("Watch app preferences session invalid");
                    }
                    WatchAppPreferencesCodec.UpdateDelta delta =
                            WatchAppPreferencesCodec.parseUpdateJson(payloadJson);
                    WatchAppPreferencesCodec.Snapshot live = BridgeIpcDispatcher.getInstance()
                            .watchAppPreferences(UUID.fromString(pair), expectedCommandEpoch);
                    validateWatchAppPreferencesUpdate(delta, live);
                    command = WatchAppPreferencesCodec.encodeUpdateCommand(payloadJson);
                }
                else if ("setActiveFace".equals(method)) {
                    nativeFaceTarget = NtkFacePayloadCodec.uuid(text(data, "faceId", 36));
                    requireNativeFace(nativeFaceTarget, false, false);
                    command = ClockFaceDeltaCommand.SELECT + nativeFaceTarget;
                }
                else if ("duplicateNativeFace".equals(method)) {
                    String source = NtkFacePayloadCodec.uuid(text(data, "sourceFaceId", 36));
                    requireNativeFace(source, true, true);
                    nativeFaceTarget = requestId;
                    command = ClockFaceDeltaCommand.DUPLICATE + source + ":" + nativeFaceTarget;
                }
                else if ("removeNativeFace".equals(method)) {
                    nativeFaceTarget = NtkFacePayloadCodec.uuid(text(data, "faceId", 36));
                    requireNativeFace(nativeFaceTarget, false, false);
                    if (BridgeIpcDispatcher.getInstance().clockFaces().ordered().size() < 2)
                        throw new IllegalArgumentException("The final Watch face cannot be removed");
                    command = ClockFaceDeltaCommand.REMOVE + nativeFaceTarget;
                }
                else if ("reorderNativeFaces".equals(method)) {
                    var order = data.getStringArrayList("faceIds");
                    var current = BridgeIpcDispatcher.getInstance().clockFaces();
                    if (order == null || current == null || order.isEmpty()) throw new IllegalArgumentException("Missing face order");
                    requireNativeFace(order.get(0), false, false);
                    if (order.size() != current.ordered().size() || !new java.util.HashSet<>(order).equals(new java.util.HashSet<>(current.ordered())))
                        throw new IllegalArgumentException("Face order must be an exact permutation");
                    command = ClockFaceDeltaCommand.REORDER + String.join(",", order);
                }
                else if ("updateNativeFace".equals(method) || "addNativeFace".equals(method)) {
                    boolean add = "addNativeFace".equals(method);
                    nativeFaceTarget = add ? requestId : NtkFacePayloadCodec.uuid(text(data, "faceId", 36));
                    if (!add) requireNativeFace(nativeFaceTarget, false, true);
                    else {
                        var current = BridgeIpcDispatcher.getInstance().clockFaces();
                        if (current == null || current.ordered().isEmpty()) throw new IllegalArgumentException("Read faces before importing");
                        requireNativeFace(current.ordered().get(0), false, true);
                    }
                    byte[] payload = data.getByteArray(add ? "archive" : "configuration");
                    if (payload == null || payload.length == 0 || payload.length > ClockFaceDeltaCommand.MAX_PAYLOAD_BYTES)
                        throw new IllegalArgumentException("Missing or oversized native face payload");
                    command = (add ? ClockFaceDeltaCommand.ADD : ClockFaceDeltaCommand.UPDATE) + nativeFaceTarget
                            + ":" + Base64.encodeToString(payload, Base64.NO_WRAP);
                }
                else if ("setNativeMonogram".equals(method)) {
                    UUID pair = UUID.fromString(text(data, "pairId", 36));
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!pair.toString().equals(OperationalWatchService.currentPairing())
                        || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch()))
                        throw new IllegalArgumentException("Monogram target changed");
                    command = MonogramPreferenceCommand.create(
                        BridgeIpcDispatcher.getInstance().monogramMirror(pair, expectedCommandEpoch), pair, expectedCommandEpoch,
                        text(data, "revision", 64), text(data, "text", 5), System.currentTimeMillis());
                }
                else if ("setNativePigmentVisibility".equals(method)) {
                    UUID pair = UUID.fromString(text(data, "pairId", 36));
                    expectedCommandEpoch = UUID.fromString(text(data, "epoch", 36));
                    if (!pair.toString().equals(OperationalWatchService.currentPairing())
                            || !expectedCommandEpoch.equals(OperationalWatchService.readyEpoch())
                            || !(data.get("sourceTimestamp") instanceof Double)
                            || !(data.get("automaticTimestamp") instanceof Double)) {
                        throw new IllegalArgumentException("Pigment target changed");
                    }
                    Bundle delta = data.getBundle("changes");
                    if (delta == null || delta.size() > PigmentPreferenceCodec.MAX_NAMES) throw new IllegalArgumentException("Invalid pigment changes");
                    Object nameRows = data.get("expectedNames");
                    Object automaticRows = data.get("expectedAutomaticNames");
                    if (!(nameRows instanceof java.util.ArrayList<?> names)
                            || names.size() > PigmentPreferenceCodec.MAX_NAMES
                            || names.stream().anyMatch(name -> !(name instanceof String))) {
                        throw new IllegalArgumentException("Missing complete pigment baseline names");
                    }
                    if (!(automaticRows instanceof java.util.ArrayList<?> automaticNames)
                            || automaticNames.size() > PigmentPreferenceCodec.MAX_NAMES
                            || automaticNames.stream().anyMatch(name -> !(name instanceof String))) {
                        throw new IllegalArgumentException("Missing complete automatic baseline names");
                    }
                    var changes = new java.util.LinkedHashMap<String, Boolean>();
                    for (String name : delta.keySet()) {
                        if (!(delta.get(name) instanceof Boolean flag)) throw new IllegalArgumentException("Invalid pigment visibility");
                        changes.put(name, flag);
                    }
                    command = PigmentPreferenceCommand.createMirror(
                            BridgeIpcDispatcher.getInstance().pigmentMirror(pair, expectedCommandEpoch),
                            pair, expectedCommandEpoch, data.getDouble("sourceTimestamp"),
                            names.stream().map(String.class::cast).collect(java.util.stream.Collectors.toList()),
                            data.getDouble("automaticTimestamp"),
                            automaticNames.stream().map(String.class::cast).collect(java.util.stream.Collectors.toList()),
                            changes, System.currentTimeMillis());
                }
                else if ("sendNotification".equals(method)) {
                    String sectionId = optionalText(data, "sectionId", 256, NotificationRelaySettings.COMPANION_PACKAGE);
                    String defaultDisplayName = NotificationRelaySettings.COMPANION_PACKAGE.equals(sectionId)
                            ? DEFAULT_TEST_SECTION_DISPLAY_NAME
                            : AppleWatchNotificationListenerService.resolveAppDisplayName(this, sectionId);
                    String sectionDisplayName = optionalText(data, "sectionDisplayName", 256, defaultDisplayName);
                    String title = optionalText(data, "title", 4096, DEFAULT_TEST_TITLE);
                    String messageBody = optionalText(data, "message", 16384, DEFAULT_TEST_MESSAGE);
                    byte[] payload = BridgeIpcDispatcher.getInstance().createBulletinPayload(
                            title, messageBody, sectionId, sectionDisplayName, true);
                    try { command = "SEND_BULLETIN:" + Base64.encodeToString(payload, Base64.NO_WRAP); }
                    finally { Arrays.fill(payload, (byte) 0); }
                    if (!OperationalCommandPolicy.isAllowed(command)) throw new IllegalArgumentException("Invalid command");
                    AppleWatchNotificationListenerService.syncTestSectionIfNeeded(this, sectionId, sectionDisplayName);
                    testNotificationSectionId = sectionId;
                } else {
                    reply(message.replyTo, RESPONSE, response(requestId, "UNIMPLEMENTED"));
                    return;
                }
                if (!OperationalCommandPolicy.isAllowed(command)) throw new IllegalArgumentException("Invalid command");
                // This is a local queue receipt, never an application ACK or proof of applied state.
                boolean queued = expectedCommandEpoch == null
                        ? OperationalWatchService.sendCommand(command, UUID.fromString(requestId))
                        : OperationalWatchService.sendCommand(command, UUID.fromString(requestId), expectedCommandEpoch);
                if (queued && testNotificationSectionId != null) {
                    AppleWatchNotificationListenerService.recordTestNotificationQueued(testNotificationSectionId);
                }
                Bundle receipt = response(requestId, queued ? "QUEUED" : "UNAVAILABLE");
                if (nativeFaceTarget != null) receipt.putString("faceId", nativeFaceTarget);
                reply(message.replyTo, RESPONSE, receipt);
            } else throw new IllegalArgumentException("Unknown request");
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            reply(message.replyTo, RESPONSE, response(requestId, "REJECTED"));
        } catch (RemoteException dead) {
            remove(message.replyTo.getBinder());
        }
    }

    private static String text(Bundle data, String key, int maxBytes) {
        String value = data.getString(key);
        if (value == null || value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalArgumentException("Missing or oversized field");
        }
        return value;
    }

    private static String optionalText(Bundle data, String key, int maxBytes, String defaultValue) {
        if (!data.containsKey(key)) {
            return defaultValue;
        }
        String value = data.getString(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalArgumentException("Oversized field");
        }
        return value;
    }

    @SuppressWarnings("deprecation")
    private static boolean requireBooleanArg(Bundle data, String primaryKey, String fallbackKey) {
        Object primary = data.get(primaryKey);
        if (primary instanceof Boolean value) {
            return value;
        }
        if (fallbackKey != null) {
            Object fallback = data.get(fallbackKey);
            if (fallback instanceof Boolean value) {
                return value;
            }
        }
        throw new IllegalArgumentException("Missing boolean value");
    }

    @SuppressWarnings("deprecation")
    private static int requireIntArg(Bundle data, String key) {
        Object raw = data.get(key);
        if (raw instanceof Integer value) {
            return value;
        }
        throw new IllegalArgumentException("Missing integer value");
    }

    @SuppressWarnings("deprecation")
    private static Integer optionalIntArg(Bundle data, String key) {
        if (!data.containsKey(key)) {
            return null;
        }
        Object raw = data.get(key);
        if (raw instanceof Integer value) {
            return value;
        }
        throw new IllegalArgumentException("Invalid integer value");
    }

    @SuppressWarnings("deprecation")
    private static Boolean optionalBooleanArg(Bundle data, String key) {
        if (!data.containsKey(key)) {
            return null;
        }
        Object raw = data.get(key);
        if (raw instanceof Boolean value) {
            return value;
        }
        throw new IllegalArgumentException("Invalid boolean value");
    }

    @SuppressWarnings("deprecation")
    private void handleSetWatchSetting(Bundle data, String requestId, Messenger replyTo) {
        String settingName = text(data, "setting", 64);
        WatchSettingsCodec.Change change = parseSetWatchSettingArgs(settingName, data.get("value"));
        String watchCommand = WatchSettingsCodec.command(change.setting().name(), change.value());
        if (!OperationalCommandPolicy.isAllowed(watchCommand)) {
            throw new IllegalArgumentException("Invalid Watch setting command");
        }
        WatchSettingsStore.StoredSetting stored = new WatchSettingsStore(this)
                .recordPhoneWrite(change.setting(), change.value());
        if (stored == null) {
            reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
            return;
        }
        boolean watchQueued = false;
        UUID readyEpoch = OperationalWatchService.readyEpoch();
        if (readyEpoch != null) {
            watchQueued = OperationalWatchService.sendCommand(
                    watchCommand, UUID.fromString(requestId), readyEpoch);
        }
        Bundle result = response(requestId, watchQueued ? "QUEUED" : "STORED");
        result.putBoolean("stored", true);
        result.putBoolean("watchQueued", watchQueued);
        result.putString("setting", change.setting().name());
        WatchSettingsStore.putTypedScalar(result, "value", stored.value(), change.setting().valueType());
        reply(replyTo, RESPONSE, result);
        publishState();
    }

    /**
     * Parses and validates polymorphic IPC scalar arguments for {@code setWatchSetting}
     * ({@code Boolean}, {@code Integer}/{@code Long}, {@code Float}/{@code Double}, {@code String})
     * fail-closed without risking {@code ClassCastException}.
     */
    static WatchSettingsCodec.Change parseSetWatchSettingArgs(String settingName, Object rawValue) {
        if (settingName == null || settingName.isEmpty() || rawValue == null) {
            throw new IllegalArgumentException("Missing Watch setting or value");
        }
        WatchSettingsCodec.Setting setting = WatchSettingsCodec.Setting.valueOf(settingName);
        return new WatchSettingsCodec.Change(setting, rawValue);
    }

    private void handleSetNotificationRelay(Bundle data, String requestId, Messenger replyTo) {
        String mode = data.getString("mode");
        NotificationRelaySettings settings = new NotificationRelaySettings(this);
        if ("nowPlayingEnabled".equals(mode)) {
            boolean stored = settings.setNowPlayingEnabled(requireBooleanArg(data, "value", null));
            if (stored) OperationalWatchService.refreshMedia();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("notificationImages".equals(mode)) {
            boolean stored = settings.setNotificationImages(requireBooleanArg(data, "value", null));
            if (stored) AppleWatchNotificationListenerService.imageSettingChanged();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("weatherMapsCompass".equals(mode)) {
            boolean stored = settings.setWeatherMapsCompass(requireBooleanArg(data, "value", null));
            if (stored) OperationalWatchService.refreshCounterparts();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("onlyWhenScreenOff".equals(mode)) {
            boolean stored = settings.updateOnlyWhenScreenOff(requireBooleanArg(data, "value", null));
            if (stored) AppleWatchNotificationListenerService.settingsChanged();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("screenOnMode".equals(mode)) {
            int screenOnMode = requireIntArg(data, "screenOnMode");
            boolean stored = settings.updateScreenOnMode(screenOnMode);
            if (stored) AppleWatchNotificationListenerService.settingsChanged();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("mirrorDnd".equals(mode)) {
            boolean enabled = requireBooleanArg(data, "enabled", "value");
            boolean stored = settings.updateMirrorDnd(enabled);
            if (stored) AppleWatchNotificationListenerService.settingsChanged();
            reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
            publishState();
            return;
        }
        if ("watchNotificationSetting".equals(mode)) {
            NotificationRelaySettings.WatchNotificationSetting setting =
                    NotificationRelaySettings.WatchNotificationSetting.fromIpcName(text(data, "setting", 64));
            boolean enabled = requireBooleanArg(data, "enabled", "value");
            boolean stored = settings.setWatchNotificationSetting(setting, enabled);
            if (!stored) {
                reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
                return;
            }
            boolean watchQueued = false;
            UUID readyEpoch = OperationalWatchService.readyEpoch();
            if (readyEpoch != null) {
                String watchCommand = WatchSettingsCodec.command(setting.codecSetting().name(), enabled);
                if (OperationalCommandPolicy.isAllowed(watchCommand)) {
                    watchQueued = OperationalWatchService.sendCommand(
                            watchCommand, UUID.fromString(requestId), readyEpoch);
                }
            }
            Bundle result = response(requestId, watchQueued ? "QUEUED" : "STORED");
            result.putBoolean("stored", true);
            result.putBoolean("watchQueued", watchQueued);
            result.putString("setting", setting.ipcName());
            result.putBoolean("enabled", enabled);
            reply(replyTo, RESPONSE, result);
            publishState();
            return;
        }
        if ("appConfig".equals(mode)) {
            String pkg = text(data, "packageName", 256);
            Integer alertLevel = optionalIntArg(data, "alertLevel");
            Integer grouping = optionalIntArg(data, "grouping");
            Boolean soundEnabled = optionalBooleanArg(data, "soundEnabled");
            NotificationRelaySettings.WatchSettingSnapshot updated =
                    settings.setPhoneAppPreferences(pkg, alertLevel, grouping, soundEnabled);
            if (updated == null) {
                reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
                return;
            }
            boolean relayReady = AppleWatchNotificationListenerService.relayReady();
            if (alertLevel != null || grouping != null || !relayReady) {
                AppleWatchNotificationListenerService.packageSettingChanged(pkg);
            } else {
                CompanionSessionState.notificationRelayChanged();
            }
            if (!relayReady) {
                sendDirectBulletinSettingsUpdate(pkg, alertLevel, grouping, soundEnabled);
            } else if (soundEnabled != null) {
                sendDirectBulletinSettingsUpdate(pkg, null, null, soundEnabled);
            }
            Bundle result = response(requestId, "STORED");
            result.putString("packageName", pkg);
            result.putBoolean("enabled", updated.prefs().allowsNotifications());
            result.putInt("alertLevel", updated.prefs().alertLevel());
            result.putInt("grouping", updated.prefs().grouping());
            result.putBoolean("soundEnabled", updated.prefs().soundEnabled());
            reply(replyTo, RESPONSE, result);
            publishState();
            return;
        }
        if ("bulkApps".equals(mode)) {
            boolean enabled = requireBooleanArg(data, "enabled", "value");
            ArrayList<String> packages = null;
            if (data.containsKey("packages")) {
                packages = data.getStringArrayList("packages");
                if (packages == null || packages.size() > NotificationRelayPolicy.MAX_APPS) {
                    throw new IllegalArgumentException("Invalid packages list");
                }
            }
            List<String> changed = settings.setAllAppsEnabled(enabled, packages);
            if (changed == null) {
                reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
                return;
            }
            AppleWatchNotificationListenerService.bulkPackageSettingsChanged(changed);
            if (!AppleWatchNotificationListenerService.relayReady()) {
                int synced = 0;
                int targetAlertLevel = enabled
                        ? BulletinDistributorCodec.ALERT_LEVEL_ALL
                        : BulletinDistributorCodec.ALERT_LEVEL_OFF;
                for (String pkg : changed) {
                    if (synced >= MAX_BULK_DIRECT_WATCH_SYNCS) break;
                    int level = enabled ? settings.appPreferences(pkg).alertLevel() : targetAlertLevel;
                    sendDirectAlertLevelUpdate(pkg, level);
                    synced++;
                }
            }
            Bundle result = response(requestId, "STORED");
            result.putInt("updatedCount", changed.size());
            reply(replyTo, RESPONSE, result);
            publishState();
            return;
        }
        if (mode != null) {
            throw new IllegalArgumentException("Unknown notification relay mode");
        }
        boolean enabledValue = requireBooleanArg(data, "value", null);
        String pkg = data.getString("packageName");
        boolean stored;
        if (pkg != null) {
            NotificationRelaySettings.AppWatchPreferences updated = settings.updatePackage(pkg, enabledValue);
            stored = updated != null;
            if (stored) {
                AppleWatchNotificationListenerService.packageSettingChanged(pkg);
                if (!AppleWatchNotificationListenerService.relayReady()) {
                    sendDirectAlertLevelUpdate(pkg, updated.alertLevel());
                }
            }
        } else {
            stored = settings.update(null, enabledValue);
            if (stored) {
                AppleWatchNotificationListenerService.settingsChanged();
            }
        }
        reply(replyTo, RESPONSE, response(requestId, stored ? "STORED" : "REJECTED"));
        publishState();
    }

    private void handleListNotificationApps(String requestId, Messenger replyTo) {
        NotificationRelaySettings.AppCatalogSnapshot catalog =
                new NotificationRelaySettings(this).loadAppCatalog();
        ArrayList<Bundle> rows = new ArrayList<>(catalog.apps().size());
        for (NotificationRelaySettings.AppCatalogEntry entry : catalog.apps()) {
            Bundle row = new Bundle();
            row.putString("packageName", entry.packageName());
            row.putString("label", entry.label());
            row.putString("name", entry.label());
            row.putBoolean("enabled", entry.enabled());
            row.putBoolean("observed", entry.observed());
            row.putInt("alertLevel", entry.prefs().alertLevel());
            row.putInt("grouping", entry.prefs().grouping());
            row.putBoolean("soundEnabled", entry.prefs().soundEnabled());
            rows.add(row);
        }
        Bundle result = response(requestId, "OK");
        result.putParcelableArrayList("apps", rows);
        result.putLong("catalogRevision", catalog.catalogRevision());
        result.putInt("blockedCount", catalog.blockedCount());
        result.putInt("quietCount", catalog.quietCount());
        reply(replyTo, RESPONSE, result);
    }

    private void handleGetNotificationAppIcons(Bundle data, String requestId, Messenger replyTo) {
        ArrayList<String> requested = data.getStringArrayList("packages");
        if (requested == null || requested.size() > NotificationRelayPolicy.MAX_APPS) {
            throw new IllegalArgumentException("Invalid packages list");
        }
        NotificationRelaySettings.IconBatchSelection selection =
                NotificationRelaySettings.selectIconBatchPackages(requested);
        List<String> batch = selection.packages();
        int requestedCount = requested.size();
        boolean capped = selection.capped();
        if (destroyed || iconExecutor.isShutdown()) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
            return;
        }
        var appContext = getApplicationContext();
        try {
            iconExecutor.execute(() -> {
                try {
                    Map<String, byte[]> rendered = NotificationRelaySettings.collectCompanionIcons(
                            batch, pkg -> WatchAppIconRenderer.shared().renderCompanionIcon(appContext, pkg));
                    Bundle icons = new Bundle();
                    for (Map.Entry<String, byte[]> entry : rendered.entrySet()) {
                        icons.putByteArray(entry.getKey(), entry.getValue());
                    }
                    Bundle result = response(requestId, "OK");
                    result.putBundle("icons", icons);
                    result.putInt("requestedCount", requestedCount);
                    result.putInt("returnedCount", icons.size());
                    result.putBoolean("capped", capped);
                    main.post(() -> {
                        if (!destroyed) {
                            reply(replyTo, RESPONSE, result);
                        }
                    });
                } catch (RuntimeException failed) {
                    main.post(() -> {
                        if (!destroyed) {
                            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
                        }
                    });
                }
            });
        } catch (RejectedExecutionException unavailable) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleNotificationDiagnostics(String requestId, Messenger replyTo) {
        List<NotificationDeliveryDiagnostics.Entry> snapshot =
                AppleWatchNotificationListenerService.diagnosticsSnapshot();
        ArrayList<Bundle> rows = new ArrayList<>(snapshot.size());
        for (NotificationDeliveryDiagnostics.Entry entry : snapshot) {
            Bundle row = new Bundle();
            row.putLong("timestampMs", entry.timestampMs());
            row.putString("sectionId", entry.sectionId());
            row.putString("kind", entry.kind().name());
            row.putString("detailCode", entry.detailCode());
            rows.add(row);
        }
        Bundle result = response(requestId, "OK");
        result.putParcelableArrayList("entries", rows);
        result.putLong("lastLightsObservedMs", AppleWatchNotificationListenerService.lastLightsObservedMs());
        Boolean lastPlayed = AppleWatchNotificationListenerService.lastLightsPlayed();
        if (lastPlayed != null) {
            result.putBoolean("lastLightsPlayed", lastPlayed);
        }
        reply(replyTo, RESPONSE, result);
    }

    private void handleReadSoftwareUpdateTerms(Bundle data, String requestId, Messenger replyTo) {
        String pair = text(data, "pairId", 36);
        UUID epoch = UUID.fromString(text(data, "epoch", 36));
        String build = text(data, "build", 32);
        if (!SoftwareUpdateSession.validBuild(build)) {
            throw new IllegalArgumentException("Invalid build");
        }
        if (!BridgeIpcDispatcher.getInstance().isConnected()
                || !pair.equals(OperationalWatchService.currentPairing())
                || !epoch.equals(OperationalWatchService.readyEpoch())) {
            throw new IllegalArgumentException("Update session changed");
        }
        String observedUpdateJson = CompanionSessionState.snapshot().getString("softwareUpdateJson");
        byte[] terms = readSoftwareUpdateTermsFile(
                getFilesDir().toPath(), build, observedUpdateJson, pair, epoch);
        if (terms == null) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
            return;
        }
        Bundle result = response(requestId, "OK");
        result.putByteArray("termsUtf8", terms);
        reply(replyTo, RESPONSE, result);
    }

    private void handleGetWatchApps(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchAppCatalogCodec.Snapshot liveSnapshot = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveSnapshot = dispatcher.watchApps(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveSnapshot = null;
                }
            }
        }
        java.io.File filesDir = getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        WatchAppsLookup lookup = resolveWatchAppsForIpc(
                liveSnapshot,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchAppsLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchAppsUtf8", lookup.utf8());
                result.putLong("watchAppsRevision", lookup.revision());
                result.putLong("watchAppsObservedAt", lookup.observedAt());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchAppsLookup(boolean live, byte[] utf8, long revision, long observedAt) { }

    static WatchAppsLookup resolveWatchAppsForIpc(
            WatchAppCatalogCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        WatchAppCatalogCodec.Snapshot resolved = liveSnapshot;
        boolean live = liveSnapshot != null;
        if (resolved == null && hasPair && filesDir != null && savedPairText != null && !savedPairText.isEmpty()) {
            try {
                UUID savedPair = UUID.fromString(savedPairText);
                if (savedPair.toString().equalsIgnoreCase(savedPairText)) {
                    WatchAppCatalogCodec.Snapshot cached = WatchAppCatalogStore.load(filesDir, savedPair);
                    if (cached != null) {
                        resolved = cached.asOfflineReadOnly();
                        live = false;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                resolved = null;
            }
        }
        if (resolved == null) {
            return new WatchAppsLookup(false, null, 0L, 0L);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppCatalogCodec.encodeUtf8(resolved);
        } catch (IllegalArgumentException invalid) {
            return new WatchAppsLookup(false, null, 0L, 0L);
        }
        if (utf8.length > WatchAppCatalogCodec.MAX_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new WatchAppsLookup(false, null, 0L, 0L);
        }
        return new WatchAppsLookup(live, utf8, resolved.revision(), resolved.observedAt());
    }

    private void handleGetWatchStorage(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchStorageCodec.Snapshot liveSnapshot = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveSnapshot = dispatcher.watchStorage(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveSnapshot = null;
                }
            }
        }
        java.io.File filesDir = getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        WatchStorageLookup lookup = resolveWatchStorageForIpc(
                liveSnapshot,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchStorageLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchStorageUtf8", lookup.utf8());
                result.putLong("watchStorageRevision", lookup.revision());
                result.putLong("watchStorageObservedAt", lookup.observedAt());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchStorageLookup(boolean live, byte[] utf8, long revision, long observedAt) { }

    static WatchStorageLookup resolveWatchStorageForIpc(
            WatchStorageCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        WatchStorageCodec.Snapshot resolved = liveSnapshot;
        boolean live = liveSnapshot != null;
        if (resolved == null && hasPair && filesDir != null && savedPairText != null && !savedPairText.isEmpty()) {
            try {
                UUID savedPair = UUID.fromString(savedPairText);
                if (savedPair.toString().equalsIgnoreCase(savedPairText)) {
                    WatchStorageCodec.Snapshot cached = WatchStorageStore.load(filesDir, savedPair);
                    if (cached != null) {
                        resolved = cached.asOfflineReadOnly();
                        live = false;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                resolved = null;
            }
        }
        if (resolved == null) {
            return new WatchStorageLookup(false, null, 0L, 0L);
        }
        byte[] utf8;
        try {
            utf8 = WatchStorageCodec.encodeUtf8(resolved);
        } catch (IllegalArgumentException invalid) {
            return new WatchStorageLookup(false, null, 0L, 0L);
        }
        if (utf8.length > WatchStorageCodec.MAX_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new WatchStorageLookup(false, null, 0L, 0L);
        }
        return new WatchStorageLookup(live, utf8, resolved.revision(), resolved.observedAt());
    }

    static void validateWatchAppPreferencesUpdate(
            WatchAppPreferencesCodec.UpdateDelta delta,
            WatchAppPreferencesCodec.Snapshot live) {
        if (delta == null) {
            throw new IllegalArgumentException("Missing Watch app preferences delta");
        }
        switch (delta.kind()) {
            case APP_STORE -> {
                if (live == null || !live.appStore().activeDsidPresent()) {
                    throw new IllegalArgumentException("App Store update requires observed ActiveDSID");
                }
            }
            case ICON_POSITIONS -> {
                if (live == null || !live.matchesIconPositionsUpdate(delta)) {
                    throw new IllegalArgumentException("Icon positions update requires matching observed layout");
                }
            }
            case FAVORITE_APPLICATIONS -> {
                if (live != null && delta.favoriteBundleIds().size() > live.favorites().maxFavorites()) {
                    throw new IllegalArgumentException("Favorite applications exceed maximumFavorites");
                }
            }
            case RETURN_TO_APP -> {
                if (!delta.resetToDefault()
                        && Boolean.TRUE.equals(delta.alwaysReturnInSession())
                        && (live == null || !live.returnToApp().isSessionCapable(delta.bundleId()))) {
                    throw new IllegalArgumentException("alwaysReturnInSession requires Watch-observed SessionCapable");
                }
            }
            default -> {
            }
        }
    }

    private void handleFinishWatchAppUpload(Bundle data, String requestId, Messenger replyTo) {
        WatchAppTransferDispatcher.DetachedUpload detached = appTransfers.detachForFinish(data, requestId);
        if (destroyed || appInstallFinishExecutor.isShutdown()) {
            detached.discardQuietly();
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            appInstallFinishExecutor.execute(() -> {
                try {
                    Bundle result = appTransfers.completeDetachedFinish(detached);
                    main.post(() -> {
                        if (!destroyed) {
                            reply(replyTo, RESPONSE, result);
                        }
                    });
                } catch (RuntimeException failed) {
                    detached.discardQuietly();
                    main.post(() -> {
                        if (!destroyed) {
                            reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
                        }
                    });
                }
            });
        } catch (RejectedExecutionException unavailable) {
            detached.discardQuietly();
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleGetWatchAppInstallState(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchAppInstallCodec.InstallSnapshot liveSnapshot = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveSnapshot = dispatcher.watchAppInstall(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveSnapshot = null;
                }
            }
        }
        WatchAppInstallLookup lookup = resolveWatchAppInstallForIpc(liveSnapshot);
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchAppInstallLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchAppInstallUtf8", lookup.utf8());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchAppInstallLookup(boolean live, byte[] utf8) { }

    static WatchAppInstallLookup resolveWatchAppInstallForIpc(
            WatchAppInstallCodec.InstallSnapshot liveSnapshot) {
        if (liveSnapshot == null) {
            return new WatchAppInstallLookup(false, null);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppInstallCodec.encodeInstallUtf8(liveSnapshot);
        } catch (IllegalArgumentException invalid) {
            return new WatchAppInstallLookup(false, null);
        }
        if (utf8.length > WatchAppInstallCodec.MAX_INSTALL_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new WatchAppInstallLookup(false, null);
        }
        return new WatchAppInstallLookup(true, utf8);
    }

    private void handleGetWatchProfiles(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchAppInstallCodec.ProfilesSnapshot liveSnapshot = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveSnapshot = dispatcher.watchProfiles(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveSnapshot = null;
                }
            }
        }
        WatchProfilesLookup lookup = resolveWatchProfilesForIpc(liveSnapshot);
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchProfilesLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchProfilesUtf8", lookup.utf8());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchProfilesLookup(boolean live, byte[] utf8) { }

    static WatchProfilesLookup resolveWatchProfilesForIpc(
            WatchAppInstallCodec.ProfilesSnapshot liveSnapshot) {
        if (liveSnapshot == null) {
            return new WatchProfilesLookup(false, null);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppInstallCodec.encodeProfilesUtf8(liveSnapshot);
        } catch (IllegalArgumentException invalid) {
            return new WatchProfilesLookup(false, null);
        }
        if (utf8.length > WatchAppInstallCodec.MAX_PROFILES_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new WatchProfilesLookup(false, null);
        }
        return new WatchProfilesLookup(true, utf8);
    }

    private void handleGetWatchConnectivityState(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchConnectivityCodec.LiveState liveState = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveState = dispatcher.watchConnectivity(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveState = null;
                }
            }
        }
        java.io.File filesDir = getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        WatchConnectivityLookup lookup = resolveWatchConnectivityForIpc(
                liveState,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"),
                WatchConnectivityPluginService::connectedClientCount,
                System.currentTimeMillis());
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchConnectivityLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchConnectivityUtf8", lookup.utf8());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchConnectivityLookup(boolean live, byte[] utf8) { }

    static WatchConnectivityLookup resolveWatchConnectivityForIpc(
            WatchConnectivityCodec.LiveState liveState,
            Path filesDir,
            boolean hasPair,
            String savedPairText,
            java.util.function.ToIntFunction<String> connectedClientsLookup,
            long nowWallMs) {
        UUID pairId = null;
        if (liveState != null) {
            pairId = liveState.pair();
        } else if (hasPair && savedPairText != null && WatchConnectivityCodec.isCanonicalUuid(savedPairText)) {
            pairId = UUID.fromString(savedPairText);
        }
        if (pairId == null) {
            return new WatchConnectivityLookup(false, null);
        }
        List<WatchConnectivityAllowlistStore.Binding> storedBindings =
                WatchConnectivityAllowlistStore.loadBindings(filesDir, pairId);
        List<WatchConnectivityCodec.BindingInfo> bindings = new ArrayList<>(storedBindings.size());
        for (WatchConnectivityAllowlistStore.Binding b : storedBindings) {
            int count = connectedClientsLookup != null ? Math.max(0, connectedClientsLookup.applyAsInt(b.bindingId())) : 0;
            bindings.add(b.toCodecInfo(count));
        }
        List<WatchConnectivityCodec.PendingCallerInfo> pending =
                WatchConnectivityAllowlistStore.pendingCallers(pairId);
        WatchConnectivityCodec.CombinedState combined = liveState != null
                ? new WatchConnectivityCodec.CombinedState(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        liveState.epoch(),
                        liveState.revision(),
                        liveState.observedAt(),
                        liveState.daemonReady(),
                        liveState.firstUnlocked(),
                        liveState.reachableApps(),
                        liveState.discoveredApps(),
                        liveState.activeTransfers(),
                        bindings,
                        pending,
                        null)
                : new WatchConnectivityCodec.CombinedState(
                        WatchConnectivityCodec.VERSION,
                        pairId,
                        null,
                        0L,
                        Math.max(0L, Math.min(nowWallMs, WatchConnectivityCodec.MAX_EPOCH_MS)),
                        false,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        bindings,
                        pending,
                        null);
        byte[] utf8;
        try {
            utf8 = WatchConnectivityCodec.encodeCombinedStateUtf8(combined);
        } catch (IllegalArgumentException invalid) {
            return new WatchConnectivityLookup(false, null);
        }
        return new WatchConnectivityLookup(liveState != null, utf8);
    }

    private UUID requireActiveSavedPairId(Bundle data) {
        String requestedPair = text(data, "pairId", 36);
        if (!WatchConnectivityCodec.isCanonicalUuid(requestedPair)) {
            throw new IllegalArgumentException("Invalid pairId");
        }
        String activePair = OperationalWatchService.currentPairing();
        if (activePair == null || activePair.isEmpty()) {
            Bundle snap = CompanionSessionState.snapshot();
            if (snap.getBoolean("hasPair")) {
                activePair = snap.getString("pairId");
            }
        }
        if (activePair == null || !activePair.equalsIgnoreCase(requestedPair)) {
            throw new IllegalArgumentException("pairId does not match active paired watch");
        }
        return UUID.fromString(requestedPair);
    }

    static String parseWatchConnectivityDisplayName(Bundle data) {
        if (data == null || !data.containsKey("displayName")) {
            return null;
        }
        return WatchConnectivityCodec.sanitizeDisplayString(
                data.getString("displayName"),
                WatchConnectivityCodec.MAX_DISPLAY_NAME_CHARS);
    }

    private void handleApproveWatchConnectivityPlugin(Bundle data, String requestId, Messenger replyTo) {
        UUID pairId = requireActiveSavedPairId(data);
        String androidPackage = text(data, "androidPackage", 180);
        String certSha256 = text(data, "certSha256", 64).toLowerCase(java.util.Locale.ROOT);
        String watchAppBundleId = text(data, "watchAppBundleId", 180);
        String displayName = parseWatchConnectivityDisplayName(data);
        java.io.File filesDir = getFilesDir();
        if (filesDir == null) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            WatchConnectivityAllowlistStore.Binding saved = WatchConnectivityAllowlistStore.approve(
                    filesDir.toPath(), pairId, androidPackage, certSha256,
                    watchAppBundleId, displayName, System.currentTimeMillis());
            WatchConnectivityPluginService.clearUnknownUidRateLimits();
            if (OperationalWatchService.isConnected()
                    && pairId.toString().equalsIgnoreCase(OperationalWatchService.currentPairing())) {
                OperationalWatchService.syncWatchConnectivityAllowlist(this, pairId.toString());
            }
            Bundle result = response(requestId, "APPROVED");
            result.putString("bindingId", saved.bindingId());
            result.putString("watchAppBundleId", saved.watchAppBundleId());
            reply(replyTo, RESPONSE, result);
            publishState();
        } catch (IOException diskError) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleRevokeWatchConnectivityPlugin(Bundle data, String requestId, Messenger replyTo) {
        UUID pairId = requireActiveSavedPairId(data);
        String bindingId = text(data, "bindingId", 36);
        java.io.File filesDir = getFilesDir();
        if (filesDir == null) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
            return;
        }
        try {
            WatchConnectivityAllowlistStore.Binding removed = WatchConnectivityAllowlistStore.revoke(
                    filesDir.toPath(), pairId, bindingId);
            if (removed == null) {
                reply(replyTo, RESPONSE, response(requestId, "REJECTED"));
                return;
            }
            WatchConnectivityPluginService.disconnectBinding(bindingId);
            if (OperationalWatchService.isConnected()
                    && pairId.toString().equalsIgnoreCase(OperationalWatchService.currentPairing())) {
                OperationalWatchService.syncWatchConnectivityAllowlist(this, pairId.toString());
            }
            Bundle result = response(requestId, "REVOKED");
            result.putString("bindingId", bindingId);
            reply(replyTo, RESPONSE, result);
            publishState();
        } catch (IOException diskError) {
            reply(replyTo, RESPONSE, response(requestId, "UNAVAILABLE"));
        }
    }

    private void handleGetWatchAppPreferences(String requestId, Messenger replyTo) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchAppPreferencesCodec.Snapshot liveSnapshot = null;
        if (dispatcher.isConnected()) {
            String activePairText = OperationalWatchService.currentPairing();
            UUID activeEpoch = OperationalWatchService.readyEpoch();
            if (activePairText != null && activeEpoch != null) {
                try {
                    liveSnapshot = dispatcher.watchAppPreferences(UUID.fromString(activePairText), activeEpoch);
                } catch (IllegalArgumentException ignored) {
                    liveSnapshot = null;
                }
            }
        }
        java.io.File filesDir = getFilesDir();
        Bundle sessionSnapshot = CompanionSessionState.snapshot();
        WatchAppPreferencesLookup lookup = resolveWatchAppPreferencesForIpc(
                liveSnapshot,
                filesDir == null ? null : filesDir.toPath(),
                sessionSnapshot.getBoolean("hasPair"),
                sessionSnapshot.getString("pairId"));
        try {
            Bundle result = response(requestId, "OK");
            result.putBoolean("watchAppPrefsLive", lookup.live());
            if (lookup.utf8() != null) {
                result.putByteArray("watchAppPrefsUtf8", lookup.utf8());
                result.putLong("watchAppPrefsRevision", lookup.revision());
                result.putLong("watchAppPrefsObservedAt", lookup.observedAt());
            }
            reply(replyTo, RESPONSE, result);
        } finally {
            if (lookup.utf8() != null) {
                Arrays.fill(lookup.utf8(), (byte) 0);
            }
        }
    }

    record WatchAppPreferencesLookup(boolean live, byte[] utf8, long revision, long observedAt) { }

    static WatchAppPreferencesLookup resolveWatchAppPreferencesForIpc(
            WatchAppPreferencesCodec.Snapshot liveSnapshot,
            Path filesDir,
            boolean hasPair,
            String savedPairText) {
        WatchAppPreferencesCodec.Snapshot resolved = liveSnapshot;
        boolean live = liveSnapshot != null;
        if (resolved == null && hasPair && filesDir != null && savedPairText != null && !savedPairText.isEmpty()) {
            try {
                UUID savedPair = UUID.fromString(savedPairText);
                if (savedPair.toString().equalsIgnoreCase(savedPairText)) {
                    WatchAppPreferencesCodec.Snapshot cached = WatchAppPreferencesStore.load(filesDir, savedPair);
                    if (cached != null) {
                        resolved = cached.asOfflineReadOnly();
                        live = false;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                resolved = null;
            }
        }
        if (resolved == null) {
            return new WatchAppPreferencesLookup(false, null, 0L, 0L);
        }
        byte[] utf8;
        try {
            utf8 = WatchAppPreferencesCodec.encodeUtf8(resolved);
        } catch (IllegalArgumentException invalid) {
            return new WatchAppPreferencesLookup(false, null, 0L, 0L);
        }
        if (utf8.length > WatchAppPreferencesCodec.MAX_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            return new WatchAppPreferencesLookup(false, null, 0L, 0L);
        }
        return new WatchAppPreferencesLookup(live, utf8, resolved.revision(), resolved.observedAt());
    }

    static byte[] readSoftwareUpdateTermsFile(
            Path filesDir,
            String build,
            String observedUpdateJson,
            String expectedPair,
            UUID expectedEpoch) {
        if (filesDir == null
                || expectedPair == null
                || expectedEpoch == null
                || !SoftwareUpdateSession.validBuild(build)
                || observedUpdateJson == null
                || observedUpdateJson.isEmpty()) {
            throw new IllegalArgumentException("Invalid software update terms context");
        }
        Object decoded = BoundedJson.decode(observedUpdateJson.getBytes(StandardCharsets.UTF_8), 8192);
        if (!(decoded instanceof Map<?, ?> map)
                || !expectedPair.equals(map.get("pairId"))
                || !expectedEpoch.toString().equals(map.get("epoch"))
                || !build.equals(map.get("targetBuild"))) {
            throw new IllegalArgumentException("Mismatched software update target build");
        }
        Path target = filesDir.resolve("watch-update-terms-" + build + ".txt");
        if (Files.isSymbolicLink(target)) {
            throw new IllegalArgumentException("Update terms path must not be a symlink");
        }
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Update terms path is not a regular file");
        }
        try {
            Path realDir = filesDir.toRealPath();
            Path realTarget = target.toRealPath();
            if (!realDir.equals(realTarget.getParent())) {
                throw new IllegalArgumentException("Update terms path escapes app files directory");
            }
            long size = Files.size(target);
            if (size <= 0) {
                return null;
            }
            if (size > SoftwareUpdateCodec.MAX_TERMS_BYTES) {
                throw new IllegalArgumentException("Update terms file exceeds size limit");
            }
            byte[] bytes;
            try (InputStream input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(SoftwareUpdateCodec.MAX_TERMS_BYTES + 1);
            }
            if (bytes.length == 0) {
                return null;
            }
            if (bytes.length > SoftwareUpdateCodec.MAX_TERMS_BYTES) {
                Arrays.fill(bytes, (byte) 0);
                throw new IllegalArgumentException("Update terms file exceeds size limit");
            }
            return bytes;
        } catch (IOException unavailable) {
            return null;
        }
    }

    private void handleSaveWifiCredentials(Bundle data, String requestId, Messenger replyTo) {
        try {
            if (Boolean.TRUE.equals(data.get("clear"))) {
                BridgeWifiCredentialStore.clear(this);
                reply(replyTo, RESPONSE, response(requestId, "CLEARED"));
                publishState();
                return;
            }
            WifiNetworkSyncCodec.SecurityMode security = WifiNetworkSyncCodec.SecurityMode.fromName(
                    optionalText(data, "security", 32, WifiNetworkSyncCodec.SecurityMode.WPA2_PSK.name()));
            boolean hidden = Boolean.TRUE.equals(optionalBooleanArg(data, "hidden"));
            storeWifiCredentials(text(data, "ssid", 64), text(data, "password", 128), security, hidden);
            reply(replyTo, RESPONSE, response(requestId, "STORED"));
            publishState();
        } finally {
            data.remove("password");
        }
    }

    private boolean saveInlineWifiCredentialsIfProvided(Bundle data) {
        try {
            String ssid = data.getString("ssid");
            String password = data.getString("password");
            if (ssid == null && password == null) {
                return false;
            }
            if (ssid == null || ssid.isEmpty() || password == null || password.isEmpty()) {
                throw new IllegalArgumentException("Both Wi-Fi SSID and password are required");
            }
            WifiNetworkSyncCodec.SecurityMode security = WifiNetworkSyncCodec.SecurityMode.fromName(
                    optionalText(data, "security", 32, WifiNetworkSyncCodec.SecurityMode.WPA2_PSK.name()));
            boolean hidden = Boolean.TRUE.equals(optionalBooleanArg(data, "hidden"));
            storeWifiCredentials(text(data, "ssid", 64), text(data, "password", 128), security, hidden);
            publishState();
            return true;
        } finally {
            data.remove("password");
        }
    }

    private void storeWifiCredentials(
            String ssid,
            String password,
            WifiNetworkSyncCodec.SecurityMode security,
            boolean hidden) {
        try {
            BridgeWifiCredentialStore.save(this, ssid, password, security, hidden);
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failed) {
            throw new IllegalStateException("Wi-Fi credential storage failed");
        }
    }

    private static void requireNativeFace(String id, boolean duplicate, boolean requireFresh) {
        var observation = BridgeIpcDispatcher.getInstance().clockFaces();
        long now = System.currentTimeMillis();
        long maxAgeMs = ClockFaceDeltaPlan.maxBaselineAgeMs(!requireFresh);
        if (observation == null || !observation.complete() || !BridgeIpcDispatcher.getInstance().isConnected()
                || observation.observedAt() > now + ClockFaceDeltaPlan.BASELINE_FUTURE_SKEW_MS
                || now - observation.observedAt() > maxAgeMs
                || !observation.ordered().contains(id)
                || duplicate && observation.faces().stream().noneMatch(face -> face.id().equals(id)
                    && (face.archiveBase64() != null || face.packageDigest() != null))) {
            throw new IllegalArgumentException("Refresh native face collection before changing a known UUID");
        }
    }

    private Bundle state() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        boolean connected = dispatcher.isConnected();
        Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> mergedWatchSettings =
                WatchSettingsStore.mergeWithRuntimeObservations(
                        WatchSettingsStore.snapshotAll(this),
                        dispatcher.watchSettings(),
                        connected);
        Bundle state = new Bundle();
        state.putInt("version", 1);
        state.putBoolean("connected", connected);
        state.putBoolean("phoneServicesAvailable", true);
        new NotificationRelaySettings(this).appendState(state, mergedWatchSettings);
        HealthConnectExport.appendState(this, state);
        state.putString("healthHistoryStatus", OperationalWatchService.healthHistoryStatus());
        state.putString("deviceName", "Apple Watch");
        state.putAll(CompanionSessionState.snapshot());
        state.putBoolean("bluetoothPermission", checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED);
        String savedWifiSsid = BridgeWifiCredentialStore.savedSsid(this);
        if (!savedWifiSsid.isEmpty()) {
            state.putString("savedWifiSsid", savedWifiSsid);
            state.putString("wifiSavedSecurity", BridgeWifiCredentialStore.savedSecurity(this));
            state.putBoolean("wifiSavedHidden", BridgeWifiCredentialStore.savedHidden(this));
        }
        state.putIntArray("supportedStrategies", new int[]{4, 3, 2, 1});
        state.putLong("observedAt", System.currentTimeMillis());
        String pair = OperationalWatchService.currentPairing();
        UUID epoch = OperationalWatchService.readyEpoch();
        String wcPair = (connected && pair != null)
                ? pair
                : (state.getBoolean("hasPair") ? state.getString("pairId") : null);
        if (wcPair != null && WatchConnectivityCodec.isCanonicalUuid(wcPair)) {
            UUID wcPairUuid = UUID.fromString(wcPair);
            java.io.File filesDir = getFilesDir();
            List<WatchConnectivityAllowlistStore.Binding> wcBindings =
                    WatchConnectivityAllowlistStore.loadBindings(filesDir == null ? null : filesDir.toPath(), wcPairUuid);
            List<WatchConnectivityCodec.PendingCallerInfo> wcPending =
                    WatchConnectivityAllowlistStore.pendingCallers(wcPairUuid);
            state.putString("watchConnectivityPair", wcPair);
            state.putInt("watchConnectivityBindingCount", wcBindings.size());
            state.putInt("watchConnectivityPendingApprovalCount", wcPending.size());
            if (connected && pair != null && epoch != null && pair.equalsIgnoreCase(wcPair)) {
                WatchConnectivityCodec.LiveState wcLive = dispatcher.watchConnectivity(wcPairUuid, epoch);
                if (wcLive != null) {
                    state.putString("watchConnectivityEpoch", wcLive.epoch().toString());
                    state.putLong("watchConnectivityRevision", wcLive.revision());
                    state.putLong("watchConnectivityObservedAt", wcLive.observedAt());
                    state.putBoolean("watchConnectivityDaemonReady", wcLive.daemonReady());
                    state.putInt("watchConnectivityReachableCount", wcLive.reachableApps().size());
                }
            }
        }
        if (connected && pair != null && epoch != null) {
            state.putString("faceCollectionPair", pair);
            state.putString("faceCollectionEpoch", epoch.toString());
            WatchAppCatalogCodec.Snapshot watchApps = dispatcher.watchApps(UUID.fromString(pair), epoch);
            if (watchApps != null) {
                state.putLong("watchAppsObservedAt", watchApps.observedAt());
                state.putLong("watchAppsRevision", watchApps.revision());
                state.putInt("watchAppsCount", watchApps.installed().size());
                state.putInt("watchAppsAvailableSystemCount", watchApps.availableSystem().size());
                state.putBoolean("watchAppsRemovabilityObserved", watchApps.removabilityObserved());
                state.putBoolean("watchAppsComplete", watchApps.complete());
                state.putString("watchAppsPair", watchApps.pair().toString());
                state.putString("watchAppsEpoch", watchApps.epoch().toString());
            }
            WatchStorageCodec.Snapshot watchStorage = dispatcher.watchStorage(UUID.fromString(pair), epoch);
            if (watchStorage != null) {
                state.putLong("watchStorageObservedAt", watchStorage.observedAt());
                state.putLong("watchStorageRevision", watchStorage.revision());
                state.putLong("watchStorageCapacityBytes", watchStorage.capacityBytes());
                state.putLong("watchStorageUsedBytes", watchStorage.usedBytes());
                state.putLong("watchStorageAvailableBytes", watchStorage.availableBytes());
                state.putInt("watchStorageAppCount", watchStorage.apps().size());
                state.putString("watchStoragePair", watchStorage.pair().toString());
                state.putString("watchStorageEpoch", watchStorage.epoch().toString());
            }
            WatchAppPreferencesCodec.Snapshot watchAppPrefs =
                    dispatcher.watchAppPreferences(UUID.fromString(pair), epoch);
            if (watchAppPrefs != null) {
                state.putLong("watchAppPrefsObservedAt", watchAppPrefs.observedAt());
                state.putLong("watchAppPrefsRevision", watchAppPrefs.revision());
                state.putInt("watchAppPrefsIconCount", watchAppPrefs.iconPositions().nodes().size());
                state.putInt("watchAppPrefsFavoritesCount", watchAppPrefs.favorites().bundleIds().size());
                state.putBoolean("watchAppPrefsAppStoreReady", watchAppPrefs.appStore().activeDsidPresent());
                state.putString("watchAppPrefsPair", watchAppPrefs.pair().toString());
                state.putString("watchAppPrefsEpoch", watchAppPrefs.epoch().toString());
            }
            WatchAppInstallCodec.InstallSnapshot watchAppInstall =
                    dispatcher.watchAppInstall(UUID.fromString(pair), epoch);
            if (watchAppInstall != null) {
                state.putString("watchAppInstallPair", watchAppInstall.pair().toString());
                state.putString("watchAppInstallEpoch", watchAppInstall.epoch().toString());
                state.putLong("watchAppInstallRevision", watchAppInstall.revision());
                state.putLong("watchAppInstallObservedAt", watchAppInstall.observedAt());
                state.putString("watchAppInstallState", watchAppInstall.state().name());
                state.putDouble("watchAppInstallProgress", watchAppInstall.progress());
                if (watchAppInstall.bundleId() != null) {
                    state.putString("watchAppInstallBundleId", watchAppInstall.bundleId());
                }
                state.putString("watchAppInstallInstallId", watchAppInstall.installId());
            }
            WatchAppInstallCodec.ProfilesSnapshot watchProfiles =
                    dispatcher.watchProfiles(UUID.fromString(pair), epoch);
            if (watchProfiles != null) {
                state.putString("watchProfilesPair", watchProfiles.pair().toString());
                state.putString("watchProfilesEpoch", watchProfiles.epoch().toString());
                state.putLong("watchProfilesRevision", watchProfiles.revision());
                state.putLong("watchProfilesObservedAt", watchProfiles.observedAt());
                state.putInt("watchProfilesCount", watchProfiles.profiles().size());
            }
            var monogram = dispatcher.monogramPreferences(UUID.fromString(pair), epoch);
            var textMirror = dispatcher.monogramMirror(UUID.fromString(pair), epoch);
            if (textMirror != null) {
                state.putInt("monogramMirrorVersion", 1);
                state.putString("monogramMirrorPair", textMirror.pair().toString());
                state.putString("monogramMirrorEpoch", textMirror.epoch().toString());
                state.putString("monogramMirrorRevision", textMirror.revision());
                state.putBoolean("monogramMirrorKnown", textMirror.value() != null);
                if (textMirror.value() != null) {
                    var entry = textMirror.value();
                    state.putString("monogramMirrorOrigin", entry.origin().name());
                    state.putDouble("monogramMirrorSourceTimestamp", entry.sourceTimestamp());
                    state.putLong("monogramMirrorUpdatedAt", entry.updatedAt());
                    if (entry.text() != null) state.putString("monogramMirrorText", entry.text());
                    if (entry.request() != null) state.putString("monogramMirrorRequestId", entry.request().toString());
                }
            }
            if (monogram != null) {
                state.putString("monogramPreferencePair", monogram.pair().toString());
                state.putString("monogramPreferenceEpoch", monogram.epoch().toString());
                state.putDouble("monogramPreferenceSourceTimestamp", monogram.sourceTimestamp());
                state.putLong("monogramPreferenceObservedAt", monogram.observedAt());
                if (monogram.text() != null) state.putString("monogramPreferenceText", monogram.text());
            }
            var pigments = dispatcher.pigmentPreferences(UUID.fromString(pair), epoch);
            var mirror = dispatcher.pigmentMirror(UUID.fromString(pair), epoch);
            if (mirror != null) {
                state.putInt("pigmentMirrorVersion", 2);
                state.putString("pigmentMirrorPair", mirror.pair().toString());
                state.putString("pigmentMirrorEpoch", mirror.epoch().toString());
                state.putString("pigmentMirrorOrigin", mirror.value().origin().name());
                state.putDouble("pigmentMirrorSourceTimestamp", mirror.value().sourceTimestamp());
                state.putLong("pigmentMirrorUpdatedAt", mirror.value().updatedAt());
                if (mirror.value().request() != null) state.putString("pigmentMirrorRequestId", mirror.value().request().toString());
                if (mirror.value().names() != null) state.putStringArrayList("pigmentMirrorNames", new java.util.ArrayList<>(mirror.value().names()));
                var automatic = mirror.automatic();
                if (automatic != null) {
                    state.putString("pigmentMirrorAutomaticOrigin", automatic.origin().name());
                    state.putDouble("pigmentMirrorAutomaticTimestamp", automatic.sourceTimestamp());
                    state.putLong("pigmentMirrorAutomaticUpdatedAt", automatic.updatedAt());
                    if (automatic.request() != null) state.putString("pigmentMirrorAutomaticRequestId", automatic.request().toString());
                    if (automatic.names() != null) state.putStringArrayList("pigmentMirrorAutomaticNames", new java.util.ArrayList<>(automatic.names()));
                }
            }
            if (pigments != null) {
                state.putString("pigmentPreferencePair", pigments.pair().toString());
                state.putString("pigmentPreferenceEpoch", pigments.epoch().toString());
                state.putDouble("pigmentPreferenceSourceTimestamp", pigments.sourceTimestamp());
                state.putLong("pigmentPreferenceObservedAt", pigments.observedAt());
                if (pigments.names() != null) state.putStringArrayList("pigmentPreferenceNames", new java.util.ArrayList<>(pigments.names()));
            }
            state.putBoolean("liveHeartRateActive", dispatcher.isLiveHeartRateMonitorActive());
            state.putString("watchWorkoutTriggerStatus", dispatcher.watchWorkoutTriggerStatus());
            if (dispatcher.healthSyncCompletedAtMs() > 0) {
                state.putLong("healthSyncCompletedAtMs", dispatcher.healthSyncCompletedAtMs());
            }
            var liveHr = dispatcher.liveHeartRate(UUID.fromString(pair), epoch);
            if (liveHr != null) {
                state.putDouble("liveHeartRateBpm", liveHr.bpm());
                state.putLong("liveHeartRateTimestampMs", liveHr.sampleTimestampMs());
                state.putLong("liveHeartRateReceivedAtMs", liveHr.receivedAtMs());
                state.putBoolean("liveHeartRateSpeculative", liveHr.speculative());
            }
            var health = dispatcher.healthSummary(UUID.fromString(pair), epoch);
            if (health != null) {
                if (health.dashboard() != null && health.dashboard().hasAnyData()
                        && health.dashboardJson() != null
                        && health.dashboardJson().length() <= HealthDashboardJsonCodec.MAX_JSON_BYTES) {
                    state.putBoolean("healthPresent", true);
                    state.putLong("healthObservedAt", health.observedAt());
                    state.putString("healthDashboardJson", health.dashboardJson());
                }
                if (health.snapshot().sleep().sleepPresent()) {
                    var sleep = health.snapshot().sleep();
                    state.putBoolean("sleepPresent", true);
                    state.putLong("sleepObservedAt", health.observedAt());
                    state.putLong("sleepSessionStartMs", sleep.sessionStartMs());
                    state.putLong("sleepSessionEndMs", sleep.sessionEndMs());
                    state.putInt("sleepAsleepMinutes", sleep.asleepMinutes());
                    state.putInt("sleepAwakeMinutes", sleep.awakeMinutes());
                    state.putInt("sleepCoreMinutes", sleep.coreMinutes());
                    state.putInt("sleepDeepMinutes", sleep.deepMinutes());
                    state.putInt("sleepRemMinutes", sleep.remMinutes());
                    state.putInt("sleepUnspecifiedMinutes", sleep.asleepUnspecifiedMinutes());
                    state.putBoolean("sleepInBedPresent", sleep.inBedPresent());
                    if (sleep.inBedPresent() && sleep.inBedMinutes() != null) {
                        state.putInt("sleepInBedMinutes", sleep.inBedMinutes());
                    }
                    state.putInt("sleepWindowMinutes", sleep.windowMinutes());
                    state.putInt("sleepMaskedUnionMinutes", sleep.maskedUnionMinutes());
                    state.putInt("sleepWindowUncoveredMinutes", sleep.uncoveredMinutes());
                    state.putInt("sleepStageOverlapMinutes", sleep.overlapMinutes());
                    state.putInt("sleepDayBoundaryHour", sleep.sleepDayBoundaryHour());
                    if (sleep.wakeDateIso() != null) state.putString("sleepWakeDate", sleep.wakeDateIso());
                    if (sleep.boundaryStartDateIso() != null) state.putString("sleepBoundaryStartDate", sleep.boundaryStartDateIso());
                }
            }
        }
        appendWatchSettingsState(state, mergedWatchSettings);
        state.putBoolean("phoneFindAvailable", OperationalWatchService.phonePingAvailable());
        state.putBoolean("phoneFlashPermission", checkSelfPermission(android.Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED);
        PhoneFindObservation phone = dispatcher.phoneFindObservation();
        state.putBoolean("phoneFindKnown", phone != null);
        if (phone != null) {
            state.putBoolean("phoneFindActive", phone.active());
            state.putInt("phoneFindBehavior", phone.behavior());
            state.putBoolean("phoneFindLocalProbe", phone.localProbe());
            state.putBoolean("phoneFindDidPlay", phone.didPlay());
            state.putLong("phoneFindObservedAt", phone.observedAt());
            if (phone.stopReason() != null) state.putString("phoneFindStopReason", phone.stopReason());
        }
        BridgeIpcDispatcher.DeviceObservation observation = dispatcher.deviceObservation();
        BridgeIpcDispatcher.BatteryObservation battery = observation.battery();
        // Explicit -1 clears a previously displayed reading on disconnect/absent data.
        state.putInt("batteryLevel", battery.percentage() == null ? -1 : battery.percentage());
        if (battery.charging() != null) state.putBoolean("isCharging", battery.charging());
        state.putBoolean("chargingObserved", battery.charging() != null);
        if (battery.observedAt() > 0) state.putLong("batteryObservedAt", battery.observedAt());
        NanoSystemSettingsDiagnostics.About about = observation.about();
        if (about != null) {
            state.putLong("aboutObservedAt", battery.observedAt());
            optionalLong(state, "availableStorageBytes", about.availableStorageBytes());
            optionalLong(state, "numberOfApps", about.apps());
            optionalLong(state, "numberOfSongs", about.songs());
            optionalLong(state, "numberOfPhotos", about.photos());
            optionalLong(state, "purgeableSpaceBytes", about.purgeableBytes());
            optionalLong(state, "userDeletableSpaceBytes", about.userDeletableBytes());
        }
        WatchHardwareProperties.Properties deviceProps = dispatcher.watchDeviceProperties();
        if (deviceProps != null && connected) {
            if (deviceProps.serialNumber() != null && !deviceProps.serialNumber().isEmpty()) {
                state.putString("serialNumber", deviceProps.serialNumber());
            }
            if (deviceProps.bluetoothAddress() != null && !deviceProps.bluetoothAddress().isEmpty()) {
                state.putString("bluetoothAddress", deviceProps.bluetoothAddress());
            }
            if (deviceProps.wifiAddress() != null && !deviceProps.wifiAddress().isEmpty()) {
                state.putString("wifiAddress", deviceProps.wifiAddress());
            }
        }
        SysdiagnoseArchiveInventory.Snapshot sysdiagnose = dispatcher.sysdiagnoseInventory();
        if (sysdiagnose != null && connected) {
            state.putLong("sysdiagnoseObservedAt", sysdiagnose.observedAt());
            state.putInt("sysdiagnoseEntryCount", sysdiagnose.entryCount());
            state.putStringArrayList("sysdiagnoseArchives", new ArrayList<>(sysdiagnose.archives()));
        }
        var faces = dispatcher.clockFaces();
        state.putBoolean("faceCollectionKnown", faces != null && connected);
        if (faces != null && connected) {
            state.putString("faceCollectionPair", faces.pair().toString());
            state.putString("faceCollectionEpoch", faces.epoch().toString());
            state.putLong("faceCollectionObservedAt", faces.observedAt());
            byte[] catalog = new org.json.JSONObject(faces.complicationCatalog()).toString().getBytes(StandardCharsets.UTF_8);
            if (catalog.length <= NativeComplicationCatalog.MAX_BYTES) {
                state.putByteArray("faceComplicationCatalog", catalog);
                state.putBoolean("faceComplicationCatalogComplete", faces.complicationCatalogComplete());
            } else state.putBoolean("faceComplicationCatalogComplete", false);
            state.putBoolean("faceCollectionComplete", faces.complete());
            state.putBoolean("faceCollectionOrderKnown", faces.orderKnown());
            state.putBoolean("faceCollectionSelectionKnown", faces.selectionKnown());
            state.putStringArrayList("faceCollectionOrder", new java.util.ArrayList<>(faces.ordered()));
            if (faces.selectionKnown()) state.putString("activeFaceId", faces.selected());
            java.util.ArrayList<Bundle> rows = new java.util.ArrayList<>();
            for (var face : faces.faces()) {
                Bundle row = new Bundle();
                row.putString("id", face.id()); row.putString("bundle", face.bundle());
                row.putInt("configurationBytes", face.configurationBytes()); rows.add(row);
                row.putBoolean("archiveAvailable", face.archiveBase64() != null || face.packageDigest() != null);
                if (face.configuration() != null) row.putByteArray("configuration",
                        face.configuration().getBytes(StandardCharsets.UTF_8));
            }
            state.putParcelableArrayList("faceCollectionFaces", rows);
        }
        return state;
    }

    static void appendWatchSettingsState(
            Bundle state,
            Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> mergedWatchSettings) {
        appendWatchSettingsState(state, mergedWatchSettings, Bundle::new);
    }

    static void appendWatchSettingsState(
            Bundle state,
            Map<WatchSettingsCodec.Setting, WatchSettingsStore.StoredSetting> mergedWatchSettings,
            Supplier<Bundle> bundleFactory) {
        WatchSettingsStore.appendState(state, mergedWatchSettings, bundleFactory);
        if (state == null) {
            return;
        }
        // Unconditionally align all 4 legacy watchNotification* keys with the exact same merged
        // snapshot so clearing WatchSettingsStore can never leave stale booleans alongside an
        // empty watchSettings Bundle.
        for (NotificationRelaySettings.WatchNotificationSetting notifSetting
                : NotificationRelaySettings.WatchNotificationSetting.values()) {
            state.putBoolean(
                    notifSetting.stateKey(),
                    NotificationRelaySettings.readWatchNotificationBoolean(mergedWatchSettings, notifSetting));
        }
    }

    private static void optionalLong(Bundle state, String key, Long value) {
        if (value != null) state.putLong(key, value);
    }

    private Bundle handleClockCommand(String method, Bundle data, String id) {
        var clocks = OperationalWatchService.clockSync();
        if ("getClockSync".equals(method)) {
            if (clocks != null) clocks.viewing(data.getString("mode"));
            Bundle result = OperationalClockSync.status(this);
            result.putString("requestId", id);
            result.putInt("version", 1);
            result.putString("status", "CLOCK_STATUS");
            result.putString("pairId", OperationalWatchService.currentPairing());
            result.putBoolean("clockRootAvailable", OperationalWatchService.clockRootAvailable());
            UUID epoch = OperationalWatchService.readyEpoch();
            result.putString("epoch", epoch == null ? null : epoch.toString());
            return result;
        }
        if ("setClockSync".equals(method)) {
            if (!(data.get("value") instanceof Boolean enabled)) throw new IllegalArgumentException("Missing Clock setting");
            if (enabled && !AospClockAppProvider.isInstalled(this)) return response(id, "CLOCK_APP_UNAVAILABLE");
            if (enabled && OperationalWatchService.isConnected() && !OperationalWatchService.clockRootAvailable())
                return response(id, "CLOCK_ROOT_REQUIRED");
            String mode = text(data, "mode", 12);
            OperationalClockSync.setEnabled(this, mode, enabled);
            if (clocks != null) clocks.refresh(mode);
            return response(id, "SAVED");
        }
        if ("refreshClockSync".equals(method)) {
            if (clocks == null || !OperationalWatchService.isConnected()) return response(id, "UNAVAILABLE");
            clocks.refresh(text(data, "mode", 12));
            return response(id, "QUEUED");
        }
        if ("clockTimerAction".equals(method)) {
            UUID epoch = UUID.fromString(text(data, "epoch", 36));
            boolean queued = clocks != null && clocks.timerAction(text(data, "pairId", 36), epoch,
                    text(data, "action", 12), data.getString("timerId"), data.getDouble("seconds"), data.getString("label", ""));
            return response(id, queued ? "QUEUED" : "UNAVAILABLE");
        }
        if ("clockAlarmAction".equals(method)) {
            UUID epoch = UUID.fromString(text(data, "epoch", 36));
            String pair = text(data, "pairId", 36);
            String action = text(data, "action", 12);
            String alarmId = data.getString("alarmId");
            boolean needsFields = "create".equals(action) || "update".equals(action);
            int hour = needsFields ? requireIntArg(data, "hour") : data.getInt("hour", 0);
            int minute = needsFields ? requireIntArg(data, "minute") : data.getInt("minute", 0);
            int days = needsFields
                    ? (data.containsKey("days") ? requireIntArg(data, "days") : 0)
                    : data.getInt("days", 0);
            boolean enabled = needsFields
                    ? (data.containsKey("enabled") ? requireBooleanArg(data, "enabled", null) : true)
                    : data.getBoolean("enabled", true);
            String label = data.getString("label");
            if (label == null) label = "";
            boolean queued = clocks != null && clocks.alarmAction(
                    pair, epoch, action, alarmId, hour, minute, days, enabled, label);
            return response(id, queued ? "QUEUED" : "UNAVAILABLE");
        }
        return null;
    }

    private boolean handleConnectionCommand(String method, Bundle data, String id, Messenger client) {
        if (!java.util.Set.of("connectWatch", "disconnectWatch", "unpairWatch", "beginPairing", "beginOpticalPairing", "replacePairOptically", "resumeSetup", "submitPin", "selectDiscoveredWatch",
                "activationResponse", "finishSetup", "confirmSetup", "auditStockBond", "importStockBond",
                "alignStockIdentity", "probeStockReconnect").contains(method == null ? "" : method)) return false;
        Bundle observed = CompanionSessionState.snapshot();
        if ("beginOpticalPairing".equals(method) || "replacePairOptically".equals(method)) {
            byte[] payload = data.getByteArray("opticalCode");
            boolean allowLegacyOptical = allowsExperimentalStrategies(data);
            boolean valid = false;
            try (OpticalPairingCode ignored = OpticalPairingCode.parse(payload)) {
                valid = true;
            } catch (IllegalArgumentException modernInvalid) {
                if (allowLegacyOptical) {
                    try (LegacyWatchPairingCodec.LegacyOpticalCode ignored =
                                 LegacyWatchPairingCodec.LegacyOpticalCode.parse(payload)) {
                        valid = true;
                    } catch (IllegalArgumentException legacyInvalid) {
                        valid = false;
                    }
                }
            }
            if (!valid) {
                if (payload != null) java.util.Arrays.fill(payload, (byte) 0);
                reply(client, RESPONSE, response(id, "REJECTED"));
                return true;
            }
        }
        try {
        CompanionConnectionPolicy.Decision decision = CompanionConnectionPolicy.decide(method,
                new CompanionConnectionPolicy.State(
                    checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
                    observed.getBoolean("identityKnown"), observed.getBoolean("hasPair"),
                    observed.getBoolean("activationConfirmed"), observed.getBoolean("operationalEligible"),
                    java.util.Objects.equals(observed.getString("pairId"), data.getString("pairId")),
                    OperationalWatchService.hasOwner() || "CONNECTING".equals(observed.getString("connectionStatus"))
                        || "STOPPING".equals(observed.getString("connectionStatus")),
                    BridgeSetupService.busy() || observed.getBoolean("setupRunning")));
        String status = decision.name();
        switch (decision) {
            case STOP_SESSION -> {
                if (OperationalWatchService.hasOwner()) { OperationalWatchService.stop(); status = "QUEUED"; }
                else status = BridgeSetupService.command(method, data) ? "QUEUED" : "UNAVAILABLE";
            }
            case FORGET_PAIR -> {
                if (OperationalWatchService.hasOwner() || BridgeSetupService.busy()) {
                    status = "BUSY";
                } else {
                    boolean cleared = new BridgeIdentityStore(this, CompanionSessionState::log)
                            .forgetPairing(data.getString("pairId"));
                    if (cleared) {
                        BridgeIpcDispatcher.getInstance().clearHealthSummary();
                        BridgeIpcDispatcher.getInstance().clearWatchApps();
                        BridgeIpcDispatcher.getInstance().clearWatchStorage();
                        BridgeIpcDispatcher.getInstance().clearWatchAppPreferences();
                        BridgeIpcDispatcher.getInstance().clearWatchAppInstall();
                        BridgeIpcDispatcher.getInstance().clearWatchProfiles();
                        BridgeIpcDispatcher.getInstance().clearWatchConnectivity();
                        java.io.File filesDir = getFilesDir();
                        if (filesDir != null) {
                            WatchAppCatalogStore.clearAll(filesDir.toPath());
                            WatchStorageStore.clearAll(filesDir.toPath());
                            WatchAppPreferencesStore.clearAll(filesDir.toPath());
                            WatchAppPreferencesMirror.clearAll(filesDir.toPath());
                            WatchAppTransferDispatcher.clearAll(filesDir.toPath());
                            WatchConnectivityAllowlistStore.clearAll(filesDir.toPath());
                        }
                        WatchConnectivityPluginService.disconnectAllForPair(data.getString("pairId"));
                        CompanionSessionState.clearForUnpair();
                        publishState();
                        status = "APPLIED";
                    } else {
                        status = "REJECTED";
                    }
                }
            }
            case FORWARD_SETUP -> status = BridgeSetupService.command(method, data) ? "QUEUED" : "REJECTED";
            case START_OPERATIONAL -> {
                try {
                    OperationalWatchService.start(this);
                    CompanionSessionState.connection("CONNECTING");
                    status = "QUEUED";
                } catch (RuntimeException unavailable) { status = "UNAVAILABLE"; }
            }
            case START_SETUP -> {
                Bundle starting = new Bundle();
                starting.putString("setupPhase", "STARTING"); starting.putBoolean("setupRunning", true);
                CompanionSessionState.setup(starting);
                try {
                    startForegroundService(new Intent(this, BridgeSetupService.class).putExtras(data));
                    status = "QUEUED";
                } catch (RuntimeException unavailable) {
                    starting.putBoolean("setupRunning", false); starting.putString("setupPhase", "FAILED");
                    CompanionSessionState.setup(starting);
                    status = "UNAVAILABLE";
                }
            }
            default -> { }
        }
        reply(client, RESPONSE, response(id, status));
        return true;
        } finally {
            byte[] payload = data.getByteArray("opticalCode");
            if (payload != null) Arrays.fill(payload, (byte) 0);
            data.remove("opticalCode");
        }
    }

    private static boolean allowsExperimentalStrategies(Bundle data) {
        int[] strategies = data.getIntArray("strategies");
        if (strategies == null) {
            return false;
        }
        for (int strategy : strategies) {
            if (strategy >= 1 && strategy <= 3) {
                return true;
            }
        }
        return false;
    }

    private static Bundle response(String id, String status) {
        Bundle result = new Bundle();
        result.putInt("version", 1); result.putString("requestId", id); result.putString("status", status);
        return result;
    }

    private void reply(Messenger client, int what, Bundle data) {
        Message reply = Message.obtain(null, what);
        reply.setData(data);
        try { client.send(reply); }
        catch (RemoteException dead) { remove(client.getBinder()); }
    }

    private void remove(IBinder binder) {
        Client client = clients.remove(binder);
        if (client != null) binder.unlinkToDeath(client.death, 0);
    }

    static void notifyStateChanged() {
        CompanionSessionState.notificationRelayChanged();
    }

    private void sendDirectAlertLevelUpdate(String packageName, int alertLevel) {
        sendDirectBulletinSettingsUpdate(packageName, alertLevel, null, null);
    }

    private void sendDirectBulletinSettingsUpdate(
            String packageName,
            Integer alertLevel,
            Integer grouping,
            Boolean soundEnabled) {
        UUID readyEpoch = OperationalWatchService.modernReadyEpoch();
        if (readyEpoch == null || !NotificationRelaySettings.isValidExternalPackageSectionId(packageName, getPackageName())) {
            return;
        }
        if (alertLevel != null) {
            byte[] encoded = null;
            try {
                encoded = new BulletinDistributorCodec.SetNotificationsAlertLevelRequest(
                        alertLevel, packageName, true).encode();
                sendEncodedBulletinSetting(
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_ALERT_LEVEL, encoded, readyEpoch);
            } catch (IllegalArgumentException ignored) {
            } finally {
                if (encoded != null) Arrays.fill(encoded, (byte) 0);
            }
        }
        if (grouping != null) {
            byte[] encoded = null;
            try {
                encoded = new BulletinDistributorCodec.SetNotificationsGroupingRequest(
                        grouping, packageName).encode();
                sendEncodedBulletinSetting(
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_GROUPING, encoded, readyEpoch);
            } catch (IllegalArgumentException ignored) {
            } finally {
                if (encoded != null) Arrays.fill(encoded, (byte) 0);
            }
        }
        if (soundEnabled != null) {
            byte[] encoded = null;
            try {
                int sound = soundEnabled
                        ? BulletinDistributorCodec.SOUND_ON
                        : BulletinDistributorCodec.SOUND_OFF;
                encoded = new BulletinDistributorCodec.SetNotificationsSoundRequest(sound, packageName).encode();
                sendEncodedBulletinSetting(
                        BulletinDistributorCodec.TYPE_SET_NOTIFICATIONS_SOUND, encoded, readyEpoch);
            } catch (IllegalArgumentException ignored) {
            } finally {
                if (encoded != null) Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    private static void sendEncodedBulletinSetting(int protobufType, byte[] encoded, UUID readyEpoch) {
        String command = BulletinDistributorCodec.formatSettingsCommand(protobufType, encoded);
        if (OperationalCommandPolicy.isAllowed(command)) {
            OperationalWatchService.sendCommand(command, UUID.randomUUID(), readyEpoch);
        }
    }

    private void publishState() {
        main.post(() -> {
            if (clients.isEmpty()) return;
            Bundle snapshot = state();
            for (Client client : new java.util.ArrayList<>(clients.values())) reply(client.messenger, STATE, snapshot);
        });
    }

    @Override public void onConnectionStateChanged(boolean connected, String name) { publishState(); }
    @Override public void onBatteryChanged(int percentage, boolean charging) { publishState(); }
    @Override public void onActiveFaceChanged(String faceId) { publishState(); }
    @Override public void onPhoneFindStateChanged() { publishState(); }
    @Override public void onWatchSettingsChanged() { publishState(); }
    @Override public void onClockFacesChanged() { publishState(); }
    @Override public void onPigmentPreferencesChanged() { publishState(); }
    @Override public void onMonogramPreferencesChanged() { publishState(); }
    @Override public void onHealthSummaryChanged() { publishState(); }
    @Override public void onWatchDevicePropertiesChanged() { publishState(); }
    @Override public void onSysdiagnoseInventoryChanged() { publishState(); }
    @Override public void onWatchAppsChanged() { publishState(); }
    @Override public void onWatchStorageChanged() { publishState(); }
    @Override public void onWatchAppPreferencesChanged() { publishState(); }
    @Override public void onWatchAppInstallChanged() { publishState(); }
    @Override public void onWatchProfilesChanged() { publishState(); }
    @Override public void onWatchConnectivityChanged() { publishState(); }
    @Override public void onOperationStatus(BridgeCommandCodec.Status status) {
        main.post(() -> {
            Bundle receipt = response(status.id().toString(), status.stage().name());
            receipt.putString("epoch", status.epoch().toString());
            for (Client client : new java.util.ArrayList<>(clients.values())) reply(client.messenger, 103, receipt);
        });
    }

    @Override public void onDestroy() {
        destroyed = true;
        iconExecutor.shutdownNow();
        appInstallFinishExecutor.shutdownNow();
        faceTransfers.close();
        if (appTransfers != null) {
            appTransfers.close();
        }
        java.io.File filesDir = getFilesDir();
        if (filesDir != null) {
            WatchAppTransferDispatcher.clearAll(filesDir.toPath());
            WatchConnectivityAllowlistStore.clearStaging(filesDir.toPath());
        }
        CompanionSessionState.remove(sessionListener);
        BridgeIpcDispatcher.getInstance().removeStateListener(this);
        BridgeIpcDispatcher.getInstance().removeOperationListener(this);
        BridgeIpcDispatcher.getInstance().removePhoneFindListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchSettingsListener(this);
        BridgeIpcDispatcher.getInstance().removeClockFacesListener(this);
        BridgeIpcDispatcher.getInstance().removePigmentPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().removeMonogramPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().removeHealthSummaryListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchDevicePropertiesListener(this);
        BridgeIpcDispatcher.getInstance().removeSysdiagnoseInventoryListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchAppsListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchStorageListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchAppPreferencesListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchAppInstallListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchProfilesListener(this);
        BridgeIpcDispatcher.getInstance().removeWatchConnectivityListener(this);
        for (IBinder binder : new java.util.ArrayList<>(clients.keySet())) remove(binder);
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
