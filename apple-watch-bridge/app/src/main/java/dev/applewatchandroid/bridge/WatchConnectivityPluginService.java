package dev.applewatchandroid.bridge;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Base64;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated, exported third-party Android Plugin SDK endpoint for WatchConnectivity
 * ({@code Messenger} + {@code Bundle} + {@code ParcelFileDescriptor}, zero AIDL).
 *
 * <p>Strictly isolated from {@link CompanionBridgeService} ({@code COMPANION_IPC}) and
 * {@link OperationalWatchService}'s 32-slot {@code commandExecutor}. Validates
 * {@code msg.sendingUid} and unknown-UID rate limits BEFORE calling {@code msg.getData()},
 * authenticates callers via single-package {@code getPackagesForUid} + API 33
 * {@code GET_SIGNING_CERTIFICATES} fail-closed {@code SigningInfo} SHA-256 against
 * {@link WatchConnectivityAllowlistStore}, enforces per-plugin queues (16 slots) and
 * sliding-window rate limits (20 ops/10s), and streams {@code transferFile} PFDs via
 * {@code Os.fstat} {@code S_ISREG} + {@code <= 16 MiB} TOCTOU-guarded copy.</p>
 */
public final class WatchConnectivityPluginService extends Service
        implements BridgeIpcDispatcher.OnWatchConnectivityListener,
        BridgeIpcDispatcher.OnWatchConnectivityEventListener,
        BridgeIpcDispatcher.OnDeviceStateListener {

    // Plugin -> Bridge message codes
    public static final int MSG_REGISTER = 1;
    public static final int MSG_UNREGISTER = 2;
    public static final int MSG_SEND_MESSAGE = 3;
    public static final int MSG_SEND_MESSAGE_DATA = 4;
    public static final int MSG_REPLY_MESSAGE = 5;
    public static final int MSG_UPDATE_APPLICATION_CONTEXT = 6;
    public static final int MSG_TRANSFER_USER_INFO = 7;
    public static final int MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO = 8;
    public static final int MSG_TRANSFER_FILE = 9;
    public static final int MSG_CANCEL_TRANSFER = 10;
    public static final int MSG_GET_SESSION_STATE = 11;

    // Bridge -> Plugin message codes
    public static final int MSG_RESULT = 101;
    public static final int MSG_EVENT = 102;
    public static final int MSG_STATE = 103;

    static final int PER_PLUGIN_QUEUE_CAPACITY = 16;
    static final int RATE_LIMIT_MAX_OPS = 20;
    static final long RATE_LIMIT_WINDOW_MS = 10_000L;
    static final int UNKNOWN_UID_MAX_ATTEMPTS = 10;
    static final long UNKNOWN_UID_WINDOW_MS = 60_000L;
    static final int MAX_UNKNOWN_UID_TRACKED = 64;
    static final int MAX_REGISTERED_CLIENTS = 32;
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private static volatile WatchConnectivityPluginService active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService wcPluginExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "wc-plugin-worker");
        t.setDaemon(true);
        return t;
    });
    private final Map<IBinder, PluginClient> clients = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> perBindingQueuedOps = new ConcurrentHashMap<>();
    private final Map<String, SlidingWindowRateLimiter> perBindingRateLimiters = new ConcurrentHashMap<>();
    private final Map<Integer, SlidingWindowRateLimiter> unknownUidLimiters =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private Messenger endpoint;
    private volatile boolean destroyed;

    static final class PluginClient {
        final String bindingId;
        final String pairId;
        final String watchAppBundleId;
        final String androidPackage;
        final String certSha256;
        final Messenger messenger;
        final IBinder.DeathRecipient death;

        PluginClient(
                String bindingId,
                String pairId,
                String watchAppBundleId,
                String androidPackage,
                String certSha256,
                Messenger messenger,
                IBinder.DeathRecipient death) {
            this.bindingId = bindingId;
            this.pairId = pairId;
            this.watchAppBundleId = watchAppBundleId;
            this.androidPackage = androidPackage;
            this.certSha256 = certSha256;
            this.messenger = messenger;
            this.death = death;
        }
    }

    @FunctionalInterface
    interface EventDeliverer {
        void deliver(PluginClient client, WatchConnectivityCodec.Event event, Path fileToDeliver);
    }

    record CallerIdentity(String androidPackage, String certSha256) {
        @Override
        public String toString() {
            return "CallerIdentity[redacted]";
        }
    }

    /** Sliding-window rate limiter using monotonic timestamps. */
    static final class SlidingWindowRateLimiter {
        private final int maxEvents;
        private final long windowMs;
        private final ArrayDeque<Long> timestamps = new ArrayDeque<>();

        SlidingWindowRateLimiter(int maxEvents, long windowMs) {
            this.maxEvents = maxEvents;
            this.windowMs = windowMs;
        }

        synchronized boolean isRateLimited(long nowMonoMs) {
            long cutoff = nowMonoMs - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.removeFirst();
            }
            return timestamps.size() >= maxEvents;
        }

        synchronized boolean tryAcquire(long nowMonoMs) {
            if (isRateLimited(nowMonoMs)) {
                return false;
            }
            timestamps.addLast(nowMonoMs);
            return true;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        active = this;
        endpoint = new Messenger(new Handler(Looper.getMainLooper()) {
            @Override
            public void handleMessage(Message msg) {
                handleIncomingMessage(msg);
            }
        });
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.addWatchConnectivityListener(this);
        dispatcher.addWatchConnectivityEventListener(this);
        dispatcher.addStateListener(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return endpoint.getBinder();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (active == this) {
            active = null;
        }
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.removeWatchConnectivityListener(this);
        dispatcher.removeWatchConnectivityEventListener(this);
        dispatcher.removeStateListener(this);
        for (IBinder binder : new ArrayList<>(clients.keySet())) {
            removeClient(binder);
        }
        wcPluginExecutor.shutdownNow();
        perBindingQueuedOps.clear();
        perBindingRateLimiters.clear();
        unknownUidLimiters.clear();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    static int connectedClientCount(String bindingId) {
        WatchConnectivityPluginService service = active;
        if (service == null || bindingId == null) {
            return 0;
        }
        int count = 0;
        for (PluginClient client : service.clients.values()) {
            if (bindingId.equalsIgnoreCase(client.bindingId)) {
                count++;
            }
        }
        return count;
    }

    static void disconnectBinding(String bindingId) {
        WatchConnectivityPluginService service = active;
        if (service == null || bindingId == null) {
            return;
        }
        service.main.post(() -> {
            for (Map.Entry<IBinder, PluginClient> entry : new ArrayList<>(service.clients.entrySet())) {
                if (bindingId.equalsIgnoreCase(entry.getValue().bindingId)) {
                    service.sendRevokedAndRemove(entry.getKey(), entry.getValue());
                }
            }
            service.perBindingQueuedOps.remove(bindingId);
            service.perBindingRateLimiters.remove(bindingId);
        });
    }

    static void disconnectAllForPair(String pairId) {
        WatchConnectivityPluginService service = active;
        if (service == null) {
            return;
        }
        service.main.post(() -> {
            for (Map.Entry<IBinder, PluginClient> entry : new ArrayList<>(service.clients.entrySet())) {
                if (pairId == null || pairId.equalsIgnoreCase(entry.getValue().pairId)) {
                    service.sendRevokedAndRemove(entry.getKey(), entry.getValue());
                }
            }
            if (pairId == null) {
                service.perBindingQueuedOps.clear();
                service.perBindingRateLimiters.clear();
            }
        });
    }

    static void clearUnknownUidRateLimits() {
        WatchConnectivityPluginService service = active;
        if (service != null) {
            service.unknownUidLimiters.clear();
        }
    }

    private void sendRevokedAndRemove(IBinder binder, PluginClient client) {
        Bundle state = new Bundle();
        state.putInt("version", WatchConnectivityCodec.VERSION);
        state.putBoolean("connected", false);
        state.putBoolean("reachable", false);
        state.putBoolean("revoked", true);
        sendToClient(client.messenger, MSG_STATE, state);
        removeClient(binder);
    }

    private void handleIncomingMessage(Message msg) {
        if (destroyed || msg == null) {
            return;
        }
        // 1. Validate sendingUid and unknown/recently-rejected UID rate limit BEFORE
        // PackageManager IPCs, allowlist disk reads, or msg.getData()!
        int uid = msg.sendingUid;
        if (!isAllowedExternalUid(uid, Process.myUid())) {
            return;
        }
        long nowMono = BridgeClock.elapsedRealtime();

        // 2. Enforce unknown/recently-rejected UID rate limit BEFORE PackageManager IPCs,
        // allowlist disk reads, or msg.getData(), then authenticate single-package SigningInfo!
        CallerIdentity caller = authenticateUidWithRateLimit(
                unknownUidLimiters, getPackageManager(), uid, nowMono);
        if (caller == null) {
            return;
        }

        UUID pairId = resolveActivePairId();
        if (pairId == null) {
            if (!recordUnknownUidAttempt(unknownUidLimiters, uid, nowMono)) {
                return;
            }
            if (msg.replyTo != null) {
                sendResult(msg.replyTo, null, "UNPAIRED", WatchConnectivityProtoCodec.WC_ERROR_DEVICE_NOT_PAIRED);
            }
            return;
        }

        java.io.File filesDir = getFilesDir();
        if (filesDir == null) {
            return;
        }
        List<WatchConnectivityAllowlistStore.Binding> callerBindings =
                WatchConnectivityAllowlistStore.findBindingsForCaller(
                        filesDir.toPath(), pairId, caller.androidPackage(), caller.certSha256());

        if (callerBindings.isEmpty()) {
            // Apply unknown-UID rate limit BEFORE reading msg.getData()!
            if (!recordUnknownUidAttempt(unknownUidLimiters, uid, nowMono)) {
                return;
            }
            if (msg.what == MSG_REGISTER) {
                String requestedWatchApp = null;
                String reqId = null;
                Bundle peek = null;
                try {
                    peek = msg.getData();
                    if (peek != null) {
                        peek.setClassLoader(null);
                        requestedWatchApp = peek.getString("watchAppBundleId");
                        reqId = peek.getString("requestId");
                    }
                } catch (RuntimeException ignored) {
                    requestedWatchApp = null;
                } finally {
                    closeParcelFdQuietly(peek);
                }
                if (WatchConnectivityAllowlistStore.recordPendingCaller(
                        pairId,
                        caller.androidPackage(),
                        caller.certSha256(),
                        requestedWatchApp,
                        System.currentTimeMillis())) {
                    CompanionBridgeService.notifyStateChanged();
                }
                if (msg.replyTo != null) {
                    sendResult(msg.replyTo, safeRequestId(reqId), "PENDING_APPROVAL",
                            WatchConnectivityProtoCodec.WC_ERROR_SESSION_NOT_ACTIVATED);
                }
            } else if (msg.replyTo != null) {
                sendResult(msg.replyTo, null, "UNAUTHORIZED",
                        WatchConnectivityProtoCodec.WC_ERROR_SESSION_NOT_ACTIVATED);
            }
            return;
        }

        // Caller is allowlisted; clear any prior pending/unknown-UID penalty.
        unknownUidLimiters.remove(uid);

        // 3. Caller is authenticated & allowlisted; NOW safely inspect Bundle with strict ClassLoader!
        Bundle data = msg.getData();
        if (data == null) {
            if (msg.replyTo != null) {
                sendResult(msg.replyTo, null, "REJECTED", WatchConnectivityProtoCodec.WC_ERROR_INVALID_PARAMETER);
            }
            return;
        }
        boolean fdOwnershipTransferred = false;
        try {
            data.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
            String requestId = safeRequestId(data.getString("requestId"));
            if (data.getInt("version", 0) != WatchConnectivityCodec.VERSION) {
                if (msg.replyTo != null) {
                    sendResult(msg.replyTo, requestId, "REJECTED", WatchConnectivityProtoCodec.WC_ERROR_INVALID_PARAMETER);
                }
                return;
            }

            // Select the caller's authorized binding; NEVER trust an unapproved watchAppBundleId!
            WatchConnectivityAllowlistStore.Binding binding = selectAuthorizedBinding(
                    callerBindings, data.getString("watchAppBundleId"));
            if (binding == null) {
                if (msg.replyTo != null) {
                    sendResult(msg.replyTo, requestId, "UNAUTHORIZED",
                            WatchConnectivityProtoCodec.WC_ERROR_INVALID_PARAMETER);
                }
                return;
            }

            if (msg.what == MSG_UNREGISTER) {
                if (msg.replyTo != null) {
                    removeClient(msg.replyTo.getBinder());
                    sendResult(msg.replyTo, requestId, "UNREGISTERED", 0);
                }
                return;
            }

            if (msg.what == MSG_REGISTER) {
                if (msg.replyTo == null) {
                    return;
                }
                final IBinder binder = msg.replyTo.getBinder();
                if (!clients.containsKey(binder) && clients.size() >= MAX_REGISTERED_CLIENTS) {
                    sendResult(msg.replyTo, requestId, "REJECTED", WatchConnectivityProtoCodec.WC_ERROR_GENERIC);
                    return;
                }
                removeClient(binder);
                PluginClient client = new PluginClient(
                        binding.bindingId(),
                        pairId.toString(),
                        binding.watchAppBundleId(),
                        caller.androidPackage(),
                        caller.certSha256(),
                        msg.replyTo,
                        () -> main.post(() -> removeClient(binder)));
                try {
                    binder.linkToDeath(client.death, 0);
                } catch (RemoteException dead) {
                    return;
                }
                clients.put(binder, client);
                sendResult(msg.replyTo, requestId, "REGISTERED", 0);
                sendStateToClient(client);
                CompanionBridgeService.notifyStateChanged();
                return;
            }

            if (msg.what == MSG_GET_SESSION_STATE) {
                if (msg.replyTo != null) {
                    Bundle st = buildClientStateBundle(pairId, binding.watchAppBundleId());
                    if (requestId != null) {
                        st.putString("requestId", requestId);
                    }
                    st.putString("status", "OK");
                    sendToClient(msg.replyTo, MSG_RESULT, st);
                }
                return;
            }

            // Close any unexpected fileDescriptor immediately on non-file-op paths!
            if (msg.what != MSG_TRANSFER_FILE) {
                closeParcelFdQuietly(data);
                data.remove("fileDescriptor");
            }

            // Rate limit & per-plugin bounded queue (16 slots) for outbound operations!
            SlidingWindowRateLimiter limiter = perBindingRateLimiters.computeIfAbsent(
                    binding.bindingId(),
                    k -> new SlidingWindowRateLimiter(RATE_LIMIT_MAX_OPS, RATE_LIMIT_WINDOW_MS));
            if (!limiter.tryAcquire(nowMono)) {
                if (msg.replyTo != null) {
                    sendResult(msg.replyTo, requestId, "RATE_LIMITED",
                            WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
                }
                return;
            }

            AtomicInteger queuedCounter = perBindingQueuedOps.computeIfAbsent(
                    binding.bindingId(), k -> new AtomicInteger(0));
            if (!tryIncrementBounded(queuedCounter, PER_PLUGIN_QUEUE_CAPACITY)) {
                if (msg.replyTo != null) {
                    sendResult(msg.replyTo, requestId, "QUEUE_FULL",
                            WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
                }
                return;
            }

            final int what = msg.what;
            final Messenger replyTo = msg.replyTo;
            final Bundle copiedData = new Bundle(data);
            copiedData.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
            final Path stagingDir = filesDir.toPath().resolve(WatchConnectivityAllowlistStore.STAGING_DIR_NAME);

            try {
                wcPluginExecutor.execute(() -> {
                    try {
                        executePluginOperation(what, copiedData, requestId, binding, stagingDir, replyTo);
                    } finally {
                        closeParcelFdQuietly(copiedData);
                        queuedCounter.decrementAndGet();
                    }
                });
                fdOwnershipTransferred = true;
            } catch (RuntimeException rejected) {
                queuedCounter.decrementAndGet();
                if (replyTo != null) {
                    sendResult(replyTo, requestId, "UNAVAILABLE",
                            WatchConnectivityProtoCodec.WC_ERROR_SESSION_INACTIVE);
                }
            }
        } finally {
            if (!fdOwnershipTransferred) {
                closeParcelFdQuietly(data);
            }
        }
    }

    private void executePluginOperation(
            int what,
            Bundle data,
            String requestId,
            WatchConnectivityAllowlistStore.Binding binding,
            Path stagingDir,
            Messenger replyTo) {
        if (!OperationalWatchService.isConnected() || OperationalWatchService.readyEpoch() == null) {
            if (replyTo != null) {
                sendResult(replyTo, requestId, "NOT_CONNECTED",
                        WatchConnectivityProtoCodec.WC_ERROR_NOT_REACHABLE);
            }
            return;
        }
        try {
            if (what == MSG_CANCEL_TRANSFER) {
                String transferId = data.getString("transferId");
                if (!WatchConnectivityCodec.isCanonicalUuid(transferId)) {
                    throw new IllegalArgumentException("Invalid transferId");
                }
                boolean sent = OperationalWatchService.sendWatchConnectivityCommand(
                        WatchConnectivityCodec.formatCancelTransferCommand(transferId));
                if (replyTo != null) {
                    sendResult(replyTo, requestId, sent ? "QUEUED" : "UNAVAILABLE",
                            sent ? 0 : WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
                }
                return;
            }

            WatchConnectivityCodec.StagedCommand stagedCmd;
            Path stagedBinToCleanOnError = null;
            try {
                switch (what) {
                    case MSG_SEND_MESSAGE -> {
                        String json = requireJsonPayload(data, "payloadJson", WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                        boolean expectsReply = data.getBoolean("expectsReply", false);
                        String b64 = encodeUtf8Base64(json);
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "sendMessage",
                                binding.watchAppBundleId(), requestId, expectsReply, Boolean.TRUE,
                                b64, null, null, null, null, null);
                    }
                    case MSG_SEND_MESSAGE_DATA -> {
                        byte[] raw = data.getByteArray("payload");
                        if (raw == null || raw.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                            throw new IllegalArgumentException("Missing or oversized messageData payload");
                        }
                        boolean expectsReply = data.getBoolean("expectsReply", false);
                        String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
                        Arrays.fill(raw, (byte) 0);
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "sendMessageData",
                                binding.watchAppBundleId(), requestId, expectsReply, Boolean.FALSE,
                                b64, null, null, null, null, null);
                    }
                    case MSG_REPLY_MESSAGE -> {
                        String targetReqId = data.getString("replyToRequestId");
                        if (!WatchConnectivityCodec.isSafeToken(targetReqId, 128)) {
                            throw new IllegalArgumentException("Invalid replyToRequestId");
                        }
                        int errCode = data.getInt("errorCode", 0);
                        boolean dictMsg = data.getBoolean("dictionaryMessage", true);
                        String b64 = null;
                        if (errCode == 0) {
                            if (dictMsg) {
                                String json = requireJsonPayload(
                                        data, "payloadJson", WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                                b64 = encodeUtf8Base64(json);
                            } else {
                                byte[] raw = data.getByteArray("payload");
                                if (raw == null || raw.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                                    throw new IllegalArgumentException("Missing or oversized reply payload");
                                }
                                b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
                                Arrays.fill(raw, (byte) 0);
                            }
                        }
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "replyMessage",
                                binding.watchAppBundleId(), targetReqId, null, dictMsg,
                                b64, null, null, null, null, errCode);
                    }
                    case MSG_UPDATE_APPLICATION_CONTEXT -> {
                        String json = requireJsonPayload(data, "payloadJson", WatchConnectivityCodec.MAX_CONTEXT_BYTES);
                        String b64 = encodeUtf8Base64(json);
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "updateApplicationContext",
                                binding.watchAppBundleId(), requestId, null, Boolean.TRUE,
                                b64, null, null, null, null, null);
                    }
                    case MSG_TRANSFER_USER_INFO -> {
                        String json = requireJsonPayload(
                                data, "payloadJson", WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                        String b64 = encodeUtf8Base64(json);
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "transferUserInfo",
                                binding.watchAppBundleId(), requestId, null, Boolean.TRUE,
                                b64, null, null, null, null, null);
                    }
                    case MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO -> {
                        String json = requireJsonPayload(
                                data, "payloadJson", WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                        String b64 = encodeUtf8Base64(json);
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "transferCurrentComplicationUserInfo",
                                binding.watchAppBundleId(), requestId, null, Boolean.TRUE,
                                b64, null, null, null, null, null);
                    }
                    case MSG_TRANSFER_FILE -> {
                        // API 33 typed Parcelable extraction!
                        ParcelFileDescriptor pfd = data.getParcelable("fileDescriptor", ParcelFileDescriptor.class);
                        if (pfd == null) {
                            throw new IllegalArgumentException("Missing transferFile ParcelFileDescriptor");
                        }
                        String fileName = IdsResourceTransferSender.sanitizeWireFileName(data.getString("fileName"));
                        String metadataJson = validateTransferFileMetadataJson(data.getString("metadataJson"));
                        String fileToken = UUID.randomUUID().toString();
                        StagedFileResult stagedFile = stageRegularFileFromPfd(
                                pfd, stagingDir, fileToken, WatchConnectivityCodec.MAX_FILE_BYTES);
                        stagedBinToCleanOnError = stagedFile.path();
                        stagedCmd = new WatchConnectivityCodec.StagedCommand(
                                WatchConnectivityCodec.VERSION, "transferFile",
                                binding.watchAppBundleId(), requestId, null, null,
                                null, metadataJson, fileToken, stagedFile.sha256Hex(), fileName, null);
                    }
                    default -> throw new IllegalArgumentException("Unsupported WC plugin message");
                }

                StagedFileResult cmdFile = writeStagedCommandFile(stagingDir, stagedCmd);
                boolean sent = OperationalWatchService.sendWatchConnectivityCommand(
                        WatchConnectivityCodec.formatSendStagedCommand(cmdFile.tokenUuid(), cmdFile.sha256Hex()));
                if (!sent) {
                    IdsResourceTransferStore.deleteFileWindowsSafe(cmdFile.path());
                    IdsResourceTransferStore.deleteFileWindowsSafe(stagedBinToCleanOnError);
                } else {
                    stagedBinToCleanOnError = null;
                }
                if (replyTo != null) {
                    sendResult(replyTo, requestId, sent ? "QUEUED" : "UNAVAILABLE",
                            sent ? 0 : WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
                }
            } catch (Exception failure) {
                IdsResourceTransferStore.deleteFileWindowsSafe(stagedBinToCleanOnError);
                throw failure;
            }
        } catch (IllegalArgumentException badParam) {
            if (replyTo != null) {
                int wcErr = badParam.getMessage() != null && badParam.getMessage().contains("exceeds")
                        ? WatchConnectivityProtoCodec.WC_ERROR_PAYLOAD_TOO_LARGE
                        : WatchConnectivityProtoCodec.WC_ERROR_INVALID_PARAMETER;
                sendResult(replyTo, requestId, "REJECTED", wcErr);
            }
        } catch (Exception ioError) {
            if (replyTo != null) {
                sendResult(replyTo, requestId, "FAILED",
                        WatchConnectivityProtoCodec.WC_ERROR_FILE_ACCESS_DENIED);
            }
        }
    }

    // --- Event & State Listeners ---

    @Override
    public void onWatchConnectivityEvent(WatchConnectivityCodec.Event event) {
        if (destroyed || event == null) {
            return;
        }
        java.io.File filesDir = getFilesDir();
        dispatchWatchConnectivityEvent(
                destroyed,
                event,
                clients.values(),
                filesDir == null ? null : filesDir.toPath(),
                task -> main.post(() -> {
                    if (!destroyed) {
                        task.run();
                    }
                }),
                this::deliverEventToClient);
    }

    static boolean dispatchWatchConnectivityEvent(
            boolean destroyed,
            WatchConnectivityCodec.Event event,
            Collection<PluginClient> allClients,
            Path filesDir,
            Executor mainExecutor,
            EventDeliverer deliverer) {
        if (destroyed || event == null || allClients == null || allClients.isEmpty()) {
            return false;
        }
        String eventPair = event.pair().toString();
        String eventCommId = event.communicationId();
        List<PluginClient> recipients = new ArrayList<>();
        for (PluginClient client : allClients) {
            if (eventPair.equalsIgnoreCase(client.pairId)
                    && eventCommId.equals(client.watchAppBundleId)) {
                recipients.add(client);
            }
        }
        if (recipients.isEmpty()) {
            return false;
        }
        Path stagedFile = null;
        if (event.stagedFilePath() != null) {
            if (filesDir == null) {
                return false;
            }
            stagedFile = resolveInboundStagedResourceFile(filesDir, eventPair, event.stagedFilePath());
            if (stagedFile == null) {
                return false;
            }
        }
        final Path fileToDeliver = stagedFile;
        mainExecutor.execute(() -> {
            for (PluginClient recipient : recipients) {
                deliverer.deliver(recipient, event, fileToDeliver);
            }
        });
        return true;
    }

    static Path resolveInboundStagedResourceFile(Path filesDir, String pairId, String stagedFilePath) {
        if (filesDir == null
                || !WatchConnectivityCodec.isCanonicalUuid(pairId)
                || !WatchConnectivityCodec.isSafeRelativeResourcePath(stagedFilePath)) {
            return null;
        }
        Path resourcesRoot = filesDir.resolve(WatchConnectivityAllowlistStore.RESOURCES_DIR_NAME);
        if (Files.isSymbolicLink(resourcesRoot)) {
            return null;
        }
        Path pairDir = resourcesRoot.resolve(pairId);
        if (!Files.exists(pairDir, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(pairDir)
                || !Files.isDirectory(pairDir, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        Path cur = pairDir;
        for (String segment : stagedFilePath.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return null;
            }
            cur = cur.resolve(segment);
            if (Files.isSymbolicLink(cur)) {
                return null;
            }
        }
        Path resolved = pairDir.resolve(stagedFilePath).normalize();
        if (!resolved.startsWith(pairDir.normalize())
                || Files.isSymbolicLink(resolved)
                || !Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            Path pairReal = pairDir.toRealPath();
            Path fileReal = resolved.toRealPath();
            if (!fileReal.startsWith(pairReal)
                    || fileReal.equals(pairReal)
                    || !Files.isRegularFile(fileReal, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            return fileReal;
        } catch (IOException unreadable) {
            return null;
        }
    }

    private void deliverEventToClient(
            PluginClient recipient,
            WatchConnectivityCodec.Event event,
            Path fileToDeliver) {
        ParcelFileDescriptor pfd = null;
        try {
            Bundle b = buildEventBundle(event);
            if (fileToDeliver != null) {
                if (Files.isSymbolicLink(fileToDeliver)
                        || !Files.isRegularFile(fileToDeliver, LinkOption.NOFOLLOW_LINKS)) {
                    return;
                }
                pfd = ParcelFileDescriptor.open(
                        fileToDeliver.toFile(), ParcelFileDescriptor.MODE_READ_ONLY);
                if (pfd == null) {
                    return;
                }
                b.putParcelable("fileDescriptor", pfd);
            }
            sendToClient(recipient.messenger, MSG_EVENT, b);
        } catch (IOException | RuntimeException unreadable) {
            // Fail closed: do not deliver unreadable file event.
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    @Override
    public void onWatchConnectivityChanged() {
        broadcastStates();
    }

    @Override
    public void onConnectionStateChanged(boolean connected, String deviceName) {
        broadcastStates();
    }

    @Override
    public void onBatteryChanged(int percentage, boolean charging) {
    }

    @Override
    public void onActiveFaceChanged(String faceId) {
    }

    private void broadcastStates() {
        if (destroyed || clients.isEmpty()) {
            return;
        }
        main.post(() -> {
            if (destroyed) {
                return;
            }
            for (PluginClient client : new ArrayList<>(clients.values())) {
                sendStateToClient(client);
            }
        });
    }

    private void sendStateToClient(PluginClient client) {
        UUID pairId = null;
        try {
            pairId = UUID.fromString(client.pairId);
        } catch (IllegalArgumentException ignored) {
        }
        Bundle state = buildClientStateBundle(pairId, client.watchAppBundleId);
        sendToClient(client.messenger, MSG_STATE, state);
    }

    private Bundle buildClientStateBundle(UUID pairId, String watchAppBundleId) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        boolean connected = dispatcher.isConnected();
        boolean daemonReady = false;
        boolean reachable = false;
        if (connected && pairId != null) {
            UUID epoch = OperationalWatchService.readyEpoch();
            if (epoch != null) {
                WatchConnectivityCodec.LiveState live = dispatcher.watchConnectivity(pairId, epoch);
                if (live != null) {
                    daemonReady = live.daemonReady();
                    reachable = live.reachableApps().contains(watchAppBundleId);
                }
            }
        }
        Bundle b = new Bundle();
        b.putInt("version", WatchConnectivityCodec.VERSION);
        b.putString("watchAppBundleId", watchAppBundleId);
        b.putBoolean("connected", connected);
        b.putBoolean("daemonReady", daemonReady);
        b.putBoolean("reachable", reachable);
        return b;
    }

    private static Bundle buildEventBundle(WatchConnectivityCodec.Event ev) {
        Bundle b = new Bundle();
        b.putInt("version", WatchConnectivityCodec.VERSION);
        b.putString("eventId", ev.eventId());
        b.putString("watchAppBundleId", ev.communicationId());
        b.putString("channel", ev.channel());
        b.putLong("observedAt", ev.observedAt());
        if (ev.requestId() != null) {
            b.putString("requestId", ev.requestId());
        }
        if (ev.expectsReply() != null) {
            b.putBoolean("expectsReply", ev.expectsReply().booleanValue());
        }
        if (ev.dictionaryMessage() != null) {
            b.putBoolean("dictionaryMessage", ev.dictionaryMessage().booleanValue());
        }
        if (ev.payloadB64() != null) {
            byte[] decoded = Base64.decode(ev.payloadB64(), Base64.NO_WRAP);
            try {
                if (Boolean.TRUE.equals(ev.dictionaryMessage())) {
                    b.putString("payloadJson", new String(decoded, StandardCharsets.UTF_8));
                } else {
                    b.putByteArray("payload", decoded.clone());
                }
            } finally {
                Arrays.fill(decoded, (byte) 0);
            }
        }
        if (ev.fileName() != null) {
            b.putString("fileName", ev.fileName());
        }
        if (ev.stagedSha256() != null) {
            b.putString("sha256", ev.stagedSha256());
        }
        if (ev.metadataB64() != null) {
            byte[] meta = Base64.decode(ev.metadataB64(), Base64.NO_WRAP);
            try {
                b.putString("metadataJson", new String(meta, StandardCharsets.UTF_8));
            } finally {
                Arrays.fill(meta, (byte) 0);
            }
        }
        if (ev.reachable() != null) {
            b.putBoolean("reachable", ev.reachable().booleanValue());
        }
        if (ev.errorCode() != null) {
            b.putInt("errorCode", ev.errorCode().intValue());
        }
        return b;
    }

    // --- Testable Static Security Primitives ---

    static boolean isAllowedExternalUid(int sendingUid, int selfUid) {
        return sendingUid > 0 && sendingUid != selfUid;
    }

    /**
     * Authenticates a caller UID via single-package {@code getPackagesForUid} and API 33
     * {@code GET_SIGNING_CERTIFICATES} fail-closed {@code SigningInfo} (rejecting
     * {@code hasMultipleSigners()} and pinning the single current {@code apkContentsSigners[0]}).
     */
    static CallerIdentity authenticateUid(PackageManager pm, int uid) {
        if (pm == null || uid <= 0) {
            return null;
        }
        String[] packages = pm.getPackagesForUid(uid);
        if (packages == null || packages.length != 1) {
            return null;
        }
        String pkg = packages[0];
        try {
            WatchConnectivityAllowlistStore.validateAndroidPackage(pkg);
        } catch (IllegalArgumentException disallowed) {
            return null;
        }
        PackageInfo info;
        try {
            info = pm.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
        } catch (PackageManager.NameNotFoundException | RuntimeException missing) {
            return null;
        }
        if (info == null) {
            return null;
        }
        String certSha256 = extractSingleSignerSha256(info.signingInfo);
        if (certSha256 == null) {
            return null;
        }
        return new CallerIdentity(pkg, certSha256);
    }

    static String extractSingleSignerSha256(SigningInfo signingInfo) {
        if (signingInfo == null || signingInfo.hasMultipleSigners()) {
            return null;
        }
        Signature[] signers = signingInfo.getApkContentsSigners();
        if (signers == null || signers.length != 1 || signers[0] == null) {
            return null;
        }
        byte[] certBytes = signers[0].toByteArray();
        if (certBytes == null || certBytes.length == 0) {
            return null;
        }
        try {
            return computeBytesSha256(certBytes);
        } finally {
            Arrays.fill(certBytes, (byte) 0);
        }
    }

    static WatchConnectivityAllowlistStore.Binding selectAuthorizedBinding(
            List<WatchConnectivityAllowlistStore.Binding> callerBindings,
            String requestedWatchAppBundleId) {
        if (callerBindings == null || callerBindings.isEmpty()) {
            return null;
        }
        if (requestedWatchAppBundleId != null && !requestedWatchAppBundleId.isEmpty()) {
            for (WatchConnectivityAllowlistStore.Binding b : callerBindings) {
                if (b.watchAppBundleId().equals(requestedWatchAppBundleId)) {
                    return b;
                }
            }
            return null;
        }
        return callerBindings.size() == 1 ? callerBindings.get(0) : null;
    }

    record StagedFileResult(String tokenUuid, Path path, String sha256Hex, long sizeBytes) {
    }

    /**
     * Validates an incoming {@link ParcelFileDescriptor} via {@code Os.fstat}
     * ({@code S_ISREG}, {@code 0 <= size <= maxBytes}) and streams it in 64 KiB chunks
     * into a private {@code 0600} staged file with a TOCTOU byte counter and buffer wipe.
     */
    static StagedFileResult stageRegularFileFromPfd(
            ParcelFileDescriptor pfd,
            Path stagingDir,
            String fileToken,
            long maxBytes) throws Exception {
        if (pfd == null || stagingDir == null || !WatchConnectivityCodec.isLowercaseCanonicalUuid(fileToken)) {
            throw new IllegalArgumentException("Invalid transferFile arguments");
        }
        try (ParcelFileDescriptor owned = pfd) {
            FileDescriptor fd = owned.getFileDescriptor();
            if (fd == null || !fd.valid()) {
                throw new IllegalArgumentException("Invalid ParcelFileDescriptor");
            }
            StructStat st = Os.fstat(fd);
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size < 0L || st.st_size > maxBytes) {
                throw new IllegalArgumentException("transferFile descriptor is not a bounded regular file");
            }
            try (InputStream in = new FileInputStream(fd)) {
                return streamToStagedFile(in, stagingDir, fileToken + ".wc.bin", fileToken, maxBytes);
            }
        }
    }

    static StagedFileResult streamToStagedFile(
            InputStream in,
            Path stagingDir,
            String fileName,
            String tokenUuid,
            long maxBytes) throws IOException {
        ensurePrivateStagingDir(stagingDir);
        Path dest = stagingDir.resolve(fileName);
        Path tmp = stagingDir.resolve(fileName + ".tmp");
        IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
        DurableFileIo.createPrivateFile(tmp);
        MessageDigest digest = newSha256();
        byte[] buf = new byte[COPY_BUFFER_BYTES];
        long total = 0L;
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n == 0) {
                        continue;
                    }
                    total += n;
                    if (total > maxBytes) {
                        throw new IllegalArgumentException("transferFile exceeds 16 MiB limit during copy");
                    }
                    digest.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                out.flush();
            }
            DurableFileIo.atomicMove(tmp, dest, true);
            DurableFileIo.syncDirectory(stagingDir);
            moved = true;
            return new StagedFileResult(tokenUuid, dest, toLowerHex(digest.digest()), total);
        } finally {
            Arrays.fill(buf, (byte) 0);
            if (!moved) {
                IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
                IdsResourceTransferStore.deleteFileWindowsSafe(dest);
            }
        }
    }

    static StagedFileResult writeStagedCommandFile(
            Path stagingDir,
            WatchConnectivityCodec.StagedCommand cmd) throws IOException {
        ensurePrivateStagingDir(stagingDir);
        String tokenUuid = UUID.randomUUID().toString();
        byte[] utf8 = WatchConnectivityCodec.encodeStagedCommandUtf8(cmd);
        Path dest = stagingDir.resolve(tokenUuid + ".wc.json");
        Path tmp = stagingDir.resolve(tokenUuid + ".wc.json.tmp");
        boolean moved = false;
        try {
            String sha256 = computeBytesSha256(utf8);
            IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
            DurableFileIo.createPrivateFile(tmp);
            try (OutputStream out = Files.newOutputStream(tmp)) {
                out.write(utf8);
                out.flush();
            }
            DurableFileIo.atomicMove(tmp, dest, true);
            DurableFileIo.syncDirectory(stagingDir);
            moved = true;
            return new StagedFileResult(tokenUuid, dest, sha256, utf8.length);
        } finally {
            Arrays.fill(utf8, (byte) 0);
            if (!moved) {
                IdsResourceTransferStore.deleteFileWindowsSafe(tmp);
                IdsResourceTransferStore.deleteFileWindowsSafe(dest);
            }
        }
    }

    private static void ensurePrivateStagingDir(Path stagingDir) throws IOException {
        if (!Files.exists(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            if (stagingDir.getParent() != null) {
                Files.createDirectories(stagingDir.getParent());
            }
            DurableFileIo.createPrivateDirectory(stagingDir);
        } else if (Files.isSymbolicLink(stagingDir)
                || !Files.isDirectory(stagingDir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("WC staging directory is invalid");
        }
    }

    static CallerIdentity authenticateUidWithRateLimit(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            PackageManager pm,
            int uid,
            long nowMono) {
        if (isUnknownUidRateLimited(limiters, uid, nowMono)) {
            return null;
        }
        CallerIdentity caller = authenticateUid(pm, uid);
        if (caller == null) {
            recordUnknownUidAttempt(limiters, uid, nowMono);
            return null;
        }
        return caller;
    }

    static boolean isUnknownUidRateLimited(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        SlidingWindowRateLimiter limiter;
        synchronized (limiters) {
            limiter = limiters.get(uid);
        }
        return limiter != null && limiter.isRateLimited(nowMono);
    }

    static boolean recordUnknownUidAttempt(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        SlidingWindowRateLimiter limiter;
        synchronized (limiters) {
            limiter = limiters.get(uid);
            if (limiter == null) {
                if (limiters.size() >= MAX_UNKNOWN_UID_TRACKED) {
                    Iterator<Integer> it = limiters.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                limiter = new SlidingWindowRateLimiter(UNKNOWN_UID_MAX_ATTEMPTS, UNKNOWN_UID_WINDOW_MS);
                limiters.put(uid, limiter);
            }
        }
        return limiter.tryAcquire(nowMono);
    }

    static String validateTransferFileMetadataJson(String metadataJson) {
        if (metadataJson == null || metadataJson.isEmpty()) {
            return null;
        }
        byte[] metadataUtf8 = metadataJson.getBytes(StandardCharsets.UTF_8);
        try {
            if (metadataUtf8.length > WatchConnectivityCodec.MAX_METADATA_JSON_BYTES) {
                throw new IllegalArgumentException("transferFile metadataJson exceeds 32 KiB");
            }
            Object parsedMeta = BoundedJson.decode(
                    metadataUtf8,
                    WatchConnectivityCodec.MAX_METADATA_JSON_BYTES);
            if (!(parsedMeta instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("transferFile metadataJson must be JSON object");
            }
            return metadataJson;
        } finally {
            Arrays.fill(metadataUtf8, (byte) 0);
        }
    }

    private UUID resolveActivePairId() {
        String activePair = OperationalWatchService.currentPairing();
        if (activePair == null || activePair.isEmpty()) {
            Bundle snap = CompanionSessionState.snapshot();
            if (snap != null && snap.getBoolean("hasPair")) {
                activePair = snap.getString("pairId");
            }
        }
        if (activePair == null || !WatchConnectivityCodec.isCanonicalUuid(activePair)) {
            return null;
        }
        return UUID.fromString(activePair);
    }

    private static boolean tryIncrementBounded(AtomicInteger counter, int max) {
        while (true) {
            int cur = counter.get();
            if (cur >= max) {
                return false;
            }
            if (counter.compareAndSet(cur, cur + 1)) {
                return true;
            }
        }
    }

    private static String requireJsonPayload(Bundle data, String key, int maxBytes) {
        String json = data.getString(key);
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing JSON payload");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length > maxBytes) {
                throw new IllegalArgumentException("JSON payload exceeds size limit");
            }
            Object parsed = BoundedJson.decode(utf8, maxBytes);
            if (!(parsed instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("WatchConnectivity dictionary payload must be JSON object");
            }
            return json;
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    private static String encodeUtf8Base64(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        try {
            return Base64.encodeToString(utf8, Base64.NO_WRAP);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static void closeParcelFdQuietly(Bundle bundle) {
        if (bundle == null) {
            return;
        }
        try {
            bundle.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
            ParcelFileDescriptor pfd = bundle.getParcelable("fileDescriptor", ParcelFileDescriptor.class);
            if (pfd != null) {
                pfd.close();
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static String safeRequestId(String id) {
        if (id == null || id.isEmpty() || !WatchConnectivityCodec.isSafeToken(id, 128)) {
            return null;
        }
        return id;
    }

    private void sendResult(Messenger target, String requestId, String status, int errorCode) {
        Bundle b = new Bundle();
        b.putInt("version", WatchConnectivityCodec.VERSION);
        if (requestId != null) {
            b.putString("requestId", requestId);
        }
        b.putString("status", status);
        b.putInt("errorCode", errorCode);
        sendToClient(target, MSG_RESULT, b);
    }

    private void sendToClient(Messenger target, int what, Bundle data) {
        if (target == null) {
            return;
        }
        Message m = Message.obtain(null, what);
        m.setData(data);
        try {
            target.send(m);
        } catch (RemoteException dead) {
            removeClient(target.getBinder());
        }
    }

    private void removeClient(IBinder binder) {
        if (binder == null) {
            return;
        }
        PluginClient removed = clients.remove(binder);
        if (removed != null) {
            try {
                binder.unlinkToDeath(removed.death, 0);
            } catch (RuntimeException ignored) {
            }
            CompanionBridgeService.notifyStateChanged();
        }
    }

    private static String computeBytesSha256(byte[] data) {
        return toLowerHex(newSha256().digest(data));
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    private static String toLowerHex(byte[] bytes) {
        char[] hex = new char[bytes.length * 2];
        char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0f];
        }
        return new String(hex);
    }
}
