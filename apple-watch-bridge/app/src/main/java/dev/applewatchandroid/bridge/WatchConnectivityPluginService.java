package dev.applewatchandroid.bridge;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.util.Base64;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

    record StagedFileResult(String tokenUuid, Path path, String sha256Hex, long sizeBytes) {
    }

    private record StagedOp(WatchConnectivityCodec.StagedCommand cmd, Path stagedBinFile) {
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
            handleUnapprovedCaller(msg, uid, pairId, caller, nowMono);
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
            String requestId = WatchConnectivityPluginSecurity.safeRequestId(data.getString("requestId"));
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

            if (tryHandleControlMessage(msg, requestId, pairId, caller, binding)) {
                return;
            }

            // Close any unexpected fileDescriptor immediately on non-file-op paths!
            if (msg.what != MSG_TRANSFER_FILE) {
                closeParcelFdQuietly(data);
                data.remove("fileDescriptor");
            }

            fdOwnershipTransferred = enqueueOutboundPluginOperation(
                    msg.what, data, requestId, binding, filesDir.toPath(), msg.replyTo, nowMono);
        } finally {
            if (!fdOwnershipTransferred) {
                closeParcelFdQuietly(data);
            }
        }
    }

    private void handleUnapprovedCaller(
            Message msg,
            int uid,
            UUID pairId,
            CallerIdentity caller,
            long nowMono) {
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
                sendResult(msg.replyTo, WatchConnectivityPluginSecurity.safeRequestId(reqId), "PENDING_APPROVAL",
                        WatchConnectivityProtoCodec.WC_ERROR_SESSION_NOT_ACTIVATED);
            }
        } else if (msg.replyTo != null) {
            sendResult(msg.replyTo, null, "UNAUTHORIZED",
                    WatchConnectivityProtoCodec.WC_ERROR_SESSION_NOT_ACTIVATED);
        }
    }

    private boolean tryHandleControlMessage(
            Message msg,
            String requestId,
            UUID pairId,
            CallerIdentity caller,
            WatchConnectivityAllowlistStore.Binding binding) {
        if (msg.what == MSG_UNREGISTER) {
            if (msg.replyTo != null) {
                removeClient(msg.replyTo.getBinder());
                sendResult(msg.replyTo, requestId, "UNREGISTERED", 0);
            }
            return true;
        }
        if (msg.what == MSG_REGISTER) {
            if (msg.replyTo == null) {
                return true;
            }
            final IBinder binder = msg.replyTo.getBinder();
            if (!clients.containsKey(binder) && clients.size() >= MAX_REGISTERED_CLIENTS) {
                sendResult(msg.replyTo, requestId, "REJECTED", WatchConnectivityProtoCodec.WC_ERROR_GENERIC);
                return true;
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
                return true;
            }
            clients.put(binder, client);
            sendResult(msg.replyTo, requestId, "REGISTERED", 0);
            sendStateToClient(client);
            CompanionBridgeService.notifyStateChanged();
            return true;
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
            return true;
        }
        return false;
    }

    private boolean enqueueOutboundPluginOperation(
            int what,
            Bundle data,
            String requestId,
            WatchConnectivityAllowlistStore.Binding binding,
            Path filesDir,
            Messenger replyTo,
            long nowMono) {
        SlidingWindowRateLimiter limiter = perBindingRateLimiters.computeIfAbsent(
                binding.bindingId(),
                k -> new SlidingWindowRateLimiter(RATE_LIMIT_MAX_OPS, RATE_LIMIT_WINDOW_MS));
        if (!limiter.tryAcquire(nowMono)) {
            if (replyTo != null) {
                sendResult(replyTo, requestId, "RATE_LIMITED",
                        WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
            }
            return false;
        }

        AtomicInteger queuedCounter = perBindingQueuedOps.computeIfAbsent(
                binding.bindingId(), k -> new AtomicInteger(0));
        if (!tryIncrementBounded(queuedCounter, PER_PLUGIN_QUEUE_CAPACITY)) {
            if (replyTo != null) {
                sendResult(replyTo, requestId, "QUEUE_FULL",
                        WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
            }
            return false;
        }

        final Bundle copiedData = new Bundle(data);
        copiedData.setClassLoader(ParcelFileDescriptor.class.getClassLoader());
        final Path stagingDir = filesDir.resolve(WatchConnectivityAllowlistStore.STAGING_DIR_NAME);

        try {
            wcPluginExecutor.execute(() -> {
                try {
                    executePluginOperation(what, copiedData, requestId, binding, stagingDir, replyTo);
                } finally {
                    closeParcelFdQuietly(copiedData);
                    queuedCounter.decrementAndGet();
                }
            });
            return true;
        } catch (RuntimeException rejected) {
            queuedCounter.decrementAndGet();
            if (replyTo != null) {
                sendResult(replyTo, requestId, "UNAVAILABLE",
                        WatchConnectivityProtoCodec.WC_ERROR_SESSION_INACTIVE);
            }
            return false;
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
                executeCancelTransfer(data, requestId, replyTo);
                return;
            }
            Path stagedBinToCleanOnError = null;
            try {
                StagedOp staged = buildStagedOperation(what, data, requestId, binding, stagingDir);
                stagedBinToCleanOnError = staged.stagedBinFile();
                StagedFileResult cmdFile = writeStagedCommandFile(stagingDir, staged.cmd());
                boolean sent = OperationalWatchService.sendWatchConnectivityCommand(
                        WatchConnectivityCodec.formatSendStagedCommand(cmdFile.tokenUuid(), cmdFile.sha256Hex()));
                if (!sent) {
                    DurableFileIo.deleteEntryWindowsSafe(cmdFile.path());
                    DurableFileIo.deleteEntryWindowsSafe(stagedBinToCleanOnError);
                } else {
                    stagedBinToCleanOnError = null;
                }
                if (replyTo != null) {
                    sendResult(replyTo, requestId, sent ? "QUEUED" : "UNAVAILABLE",
                            sent ? 0 : WatchConnectivityProtoCodec.WC_ERROR_DELIVERY_FAILED);
                }
            } catch (Exception failure) {
                DurableFileIo.deleteEntryWindowsSafe(stagedBinToCleanOnError);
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

    private void executeCancelTransfer(Bundle data, String requestId, Messenger replyTo) {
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
    }

    private static StagedOp buildStagedOperation(
            int what,
            Bundle data,
            String requestId,
            WatchConnectivityAllowlistStore.Binding binding,
            Path stagingDir) throws Exception {
        String commId = binding.watchAppBundleId();
        return switch (what) {
            case MSG_SEND_MESSAGE -> {
                String json = WatchConnectivityPluginSecurity.requireJsonPayload(
                        data, "payloadJson", WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                boolean expectsReply = data.getBoolean("expectsReply", false);
                String b64 = WatchConnectivityPluginSecurity.encodeUtf8Base64(json);
                yield new StagedOp(new WatchConnectivityCodec.StagedCommand(
                        WatchConnectivityCodec.VERSION, "sendMessage",
                        commId, requestId, expectsReply, Boolean.TRUE,
                        b64, null, null, null, null, null), null);
            }
            case MSG_SEND_MESSAGE_DATA -> {
                byte[] raw = data.getByteArray("payload");
                if (raw == null || raw.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                    throw new IllegalArgumentException("Missing or oversized messageData payload");
                }
                boolean expectsReply = data.getBoolean("expectsReply", false);
                String b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
                Arrays.fill(raw, (byte) 0);
                yield new StagedOp(new WatchConnectivityCodec.StagedCommand(
                        WatchConnectivityCodec.VERSION, "sendMessageData",
                        commId, requestId, expectsReply, Boolean.FALSE,
                        b64, null, null, null, null, null), null);
            }
            case MSG_REPLY_MESSAGE -> buildReplyStagedOp(data, commId);
            case MSG_UPDATE_APPLICATION_CONTEXT -> {
                String json = WatchConnectivityPluginSecurity.requireJsonPayload(
                        data, "payloadJson", WatchConnectivityCodec.MAX_CONTEXT_BYTES);
                String b64 = WatchConnectivityPluginSecurity.encodeUtf8Base64(json);
                yield new StagedOp(new WatchConnectivityCodec.StagedCommand(
                        WatchConnectivityCodec.VERSION, "updateApplicationContext",
                        commId, requestId, null, Boolean.TRUE,
                        b64, null, null, null, null, null), null);
            }
            case MSG_TRANSFER_USER_INFO -> {
                String json = WatchConnectivityPluginSecurity.requireJsonPayload(
                        data, "payloadJson", WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                String b64 = WatchConnectivityPluginSecurity.encodeUtf8Base64(json);
                yield new StagedOp(new WatchConnectivityCodec.StagedCommand(
                        WatchConnectivityCodec.VERSION, "transferUserInfo",
                        commId, requestId, null, Boolean.TRUE,
                        b64, null, null, null, null, null), null);
            }
            case MSG_TRANSFER_CURRENT_COMPLICATION_USER_INFO -> {
                String json = WatchConnectivityPluginSecurity.requireJsonPayload(
                        data, "payloadJson", WatchConnectivityCodec.MAX_USER_INFO_BYTES);
                String b64 = WatchConnectivityPluginSecurity.encodeUtf8Base64(json);
                yield new StagedOp(new WatchConnectivityCodec.StagedCommand(
                        WatchConnectivityCodec.VERSION, "transferCurrentComplicationUserInfo",
                        commId, requestId, null, Boolean.TRUE,
                        b64, null, null, null, null, null), null);
            }
            case MSG_TRANSFER_FILE -> buildTransferFileStagedOp(data, requestId, commId, stagingDir);
            default -> throw new IllegalArgumentException("Unsupported WC plugin message");
        };
    }

    private static StagedOp buildReplyStagedOp(Bundle data, String commId) {
        String targetReqId = data.getString("replyToRequestId");
        if (!WatchConnectivityCodec.isSafeToken(targetReqId, 128)) {
            throw new IllegalArgumentException("Invalid replyToRequestId");
        }
        int errCode = data.getInt("errorCode", 0);
        boolean dictMsg = data.getBoolean("dictionaryMessage", true);
        String b64 = null;
        if (errCode == 0) {
            if (dictMsg) {
                String json = WatchConnectivityPluginSecurity.requireJsonPayload(
                        data, "payloadJson", WatchConnectivityCodec.MAX_MESSAGE_BYTES);
                b64 = WatchConnectivityPluginSecurity.encodeUtf8Base64(json);
            } else {
                byte[] raw = data.getByteArray("payload");
                if (raw == null || raw.length > WatchConnectivityCodec.MAX_MESSAGE_BYTES) {
                    throw new IllegalArgumentException("Missing or oversized reply payload");
                }
                b64 = Base64.encodeToString(raw, Base64.NO_WRAP);
                Arrays.fill(raw, (byte) 0);
            }
        }
        return new StagedOp(new WatchConnectivityCodec.StagedCommand(
                WatchConnectivityCodec.VERSION, "replyMessage",
                commId, targetReqId, null, dictMsg,
                b64, null, null, null, null, errCode), null);
    }

    private static StagedOp buildTransferFileStagedOp(
            Bundle data,
            String requestId,
            String commId,
            Path stagingDir) throws Exception {
        ParcelFileDescriptor pfd = data.getParcelable("fileDescriptor", ParcelFileDescriptor.class);
        if (pfd == null) {
            throw new IllegalArgumentException("Missing transferFile ParcelFileDescriptor");
        }
        String fileName = IdsResourceTransferSender.sanitizeWireFileName(data.getString("fileName"));
        String metadataJson = validateTransferFileMetadataJson(data.getString("metadataJson"));
        String fileToken = UUID.randomUUID().toString();
        StagedFileResult stagedFile = stageRegularFileFromPfd(
                pfd, stagingDir, fileToken, WatchConnectivityCodec.MAX_FILE_BYTES);
        WatchConnectivityCodec.StagedCommand cmd = new WatchConnectivityCodec.StagedCommand(
                WatchConnectivityCodec.VERSION, "transferFile",
                commId, requestId, null, null,
                null, metadataJson, fileToken, stagedFile.sha256Hex(), fileName, null);
        return new StagedOp(cmd, stagedFile.path());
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

    // --- Preserved Testable Static Security Delegates ---

    static Path resolveInboundStagedResourceFile(Path filesDir, String pairId, String stagedFilePath) {
        return WatchConnectivityPluginSecurity.resolveInboundStagedResourceFile(filesDir, pairId, stagedFilePath);
    }

    static boolean isAllowedExternalUid(int sendingUid, int selfUid) {
        return WatchConnectivityPluginSecurity.isAllowedExternalUid(sendingUid, selfUid);
    }

    static CallerIdentity authenticateUid(PackageManager pm, int uid) {
        return WatchConnectivityPluginSecurity.authenticateUid(pm, uid);
    }

    static String extractSingleSignerSha256(SigningInfo signingInfo) {
        return WatchConnectivityPluginSecurity.extractSingleSignerSha256(signingInfo);
    }

    static WatchConnectivityAllowlistStore.Binding selectAuthorizedBinding(
            List<WatchConnectivityAllowlistStore.Binding> callerBindings,
            String requestedWatchAppBundleId) {
        return WatchConnectivityPluginSecurity.selectAuthorizedBinding(callerBindings, requestedWatchAppBundleId);
    }

    static StagedFileResult stageRegularFileFromPfd(
            ParcelFileDescriptor pfd,
            Path stagingDir,
            String fileToken,
            long maxBytes) throws Exception {
        return WatchConnectivityPluginSecurity.stageRegularFileFromPfd(pfd, stagingDir, fileToken, maxBytes);
    }

    static StagedFileResult streamToStagedFile(
            InputStream in,
            Path stagingDir,
            String fileName,
            String tokenUuid,
            long maxBytes) throws IOException {
        return WatchConnectivityPluginSecurity.streamToStagedFile(in, stagingDir, fileName, tokenUuid, maxBytes);
    }

    static StagedFileResult writeStagedCommandFile(
            Path stagingDir,
            WatchConnectivityCodec.StagedCommand cmd) throws IOException {
        return WatchConnectivityPluginSecurity.writeStagedCommandFile(stagingDir, cmd);
    }

    static CallerIdentity authenticateUidWithRateLimit(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            PackageManager pm,
            int uid,
            long nowMono) {
        return WatchConnectivityPluginSecurity.authenticateUidWithRateLimit(limiters, pm, uid, nowMono);
    }

    static boolean isUnknownUidRateLimited(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        return WatchConnectivityPluginSecurity.isUnknownUidRateLimited(limiters, uid, nowMono);
    }

    static boolean recordUnknownUidAttempt(
            Map<Integer, SlidingWindowRateLimiter> limiters,
            int uid,
            long nowMono) {
        return WatchConnectivityPluginSecurity.recordUnknownUidAttempt(limiters, uid, nowMono);
    }

    static String validateTransferFileMetadataJson(String metadataJson) {
        return WatchConnectivityPluginSecurity.validateTransferFileMetadataJson(metadataJson);
    }

    static void closeParcelFdQuietly(Bundle bundle) {
        WatchConnectivityPluginSecurity.closeParcelFdQuietly(bundle);
    }

    // --- Internal Helpers ---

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
}
