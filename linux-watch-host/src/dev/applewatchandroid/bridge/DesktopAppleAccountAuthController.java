package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Shared desktop (Linux and Windows) Apple Account authentication and Watch sync controller.
 *
 * <p>Wraps {@link AppleAccountAuthCoordinator} backed by {@link DesktopAppleAccountVault} and
 * an in-JVM {@link ProtocolHost.WatchAccountMaterialListener} (zero stdout material IPC).
 * Decodes private {@code DESKTOP_APPLE_ACCOUNT_SEND_V1:} {@code AWA1} TLV commands from stdin
 * and emits strictly sanitized {@code BRIDGE_APPLE_ACCOUNT_V1:} snapshots (forwarded as
 * {@code DESKTOP_APPLE_ACCOUNT_V1:} by {@link LinuxProtocolOutput}, never written to disk logs).</p>
 */
final class DesktopAppleAccountAuthController
        implements AutoCloseable,
                ProtocolHost.WatchAccountMaterialListener,
                ProtocolHost.DesktopAccountCommandHandler {
    private static final int MAX_PENDING_MATERIAL = 8;
    private static final int MAX_BASE64_LEN = ((DesktopAppleAccountIpcCodec.MAX_FRAME + 2) / 3) * 4;

    private record ActiveSession(UUID pair, UUID epoch) {
    }

    @FunctionalInterface
    private interface SyncAction {
        boolean enqueue(UUID pair, UUID epoch, UUID reqId) throws Exception;
    }

    private static final class MaterialResult implements AutoCloseable {
        final boolean ok;
        final String errorCode;
        final WatchAccountsInfoCodec.WatchAkDevice device;
        final WatchAnisetteCodec.AnisetteData anisette;

        MaterialResult(
                boolean ok,
                String errorCode,
                WatchAccountsInfoCodec.WatchAkDevice device,
                WatchAnisetteCodec.AnisetteData anisette) {
            this.ok = ok;
            this.errorCode = errorCode;
            this.device = device;
            this.anisette = anisette;
        }

        @Override
        public void close() {
            if (device != null) {
                device.destroy();
            }
            if (anisette != null) {
                anisette.destroy();
            }
        }
    }

    private final DesktopAppleAccountVault vault;
    private final BlockingQueue<ProtocolHost.OutboundAppMessage> outbound;
    private final DesktopWatchAccountSyncController syncController;
    private final AppleAccountAuthCoordinator coordinator;
    private final ExecutorService syncExecutor;

    private final Object transportLock = new Object();
    private UUID activePair;
    private UUID activeEpoch;
    private volatile boolean watchConnected;
    private volatile boolean closed;
    private WatchAccountsInfoCodec.Snapshot latestWatchAccounts;
    private WatchAccountSyncCodec.SyncSnapshot latestWatchAccountSync;
    private final Map<UUID, CompletableFuture<MaterialResult>> pendingMaterial = new HashMap<>();

    DesktopAppleAccountAuthController(DesktopSecretStore secrets) {
        this(secrets, null, null, DesktopAppleAccountAuthController::defaultDiagnosticLog);
    }

    DesktopAppleAccountAuthController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        this(secrets, outbound, null, DesktopAppleAccountAuthController::defaultDiagnosticLog);
    }

    DesktopAppleAccountAuthController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            AppleGsaHttpClient.HttpTransport testTransport) {
        this(secrets, outbound, testTransport, DesktopAppleAccountAuthController::defaultDiagnosticLog);
    }

    DesktopAppleAccountAuthController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            AppleGsaHttpClient.HttpTransport testTransport,
            java.util.function.Consumer<String> diagnosticLogger) {
        if (secrets == null) {
            throw new IllegalArgumentException("DesktopSecretStore is required");
        }
        this.vault = new DesktopAppleAccountVault(secrets);
        this.outbound = outbound;
        this.syncController = outbound != null
                ? new DesktopWatchAccountSyncController(secrets, outbound)
                : null;
        this.syncExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "desktop-apple-account-sync");
            t.setDaemon(true);
            return t;
        });

        AppleAccountAuthCoordinator.VaultBackend vaultBackend = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override
            public AppleAccountVaultCodec.VaultRecord load() throws Exception {
                return vault.load();
            }

            @Override
            public void save(AppleAccountVaultCodec.VaultRecord record) throws Exception {
                vault.save(record);
            }

            @Override
            public void clear() throws Exception {
                vault.clear();
            }
        };

        AppleAccountAuthCoordinator.WatchMaterialProvider watchProvider =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override
                    public boolean isWatchConnected() {
                        return isLiveWatchReady();
                    }

                    @Override
                    public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs)
                            throws IOException {
                        return DesktopAppleAccountAuthController.this.fetchWatchAkDevice(timeoutMs);
                    }

                    @Override
                    public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs)
                            throws IOException {
                        return DesktopAppleAccountAuthController.this.fetchFreshWatchAnisette(timeoutMs);
                    }
                };

        java.util.function.Consumer<String> effectiveLogger = diagnosticLogger != null
                ? diagnosticLogger
                : DesktopAppleAccountAuthController::defaultDiagnosticLog;
        this.coordinator = testTransport != null
                ? new AppleAccountAuthCoordinator(
                        vaultBackend, watchProvider, this::emitStatusSnapshot,
                        testTransport, System::currentTimeMillis, new java.security.SecureRandom(),
                        effectiveLogger)
                : new AppleAccountAuthCoordinator(
                        vaultBackend, watchProvider, this::emitStatusSnapshot,
                        effectiveLogger);
    }

    private static void defaultDiagnosticLog(String line) {
        if (line != null && !line.isEmpty()) {
            try {
                ProtocolHost.log("APPLE ACCOUNT AUTH: " + line);
            } catch (RuntimeException ignored) {
                // Never disrupt authentication flow if logging fails.
            }
        }
    }

    void publishInitialStatus() {
        coordinator.refreshFromVaultAsync();
    }

    AppleAccountAuthStatusCodec.Snapshot currentSnapshot() {
        return coordinator.snapshot();
    }

    void onPairObserved(UUID pair) {
        if (pair == null) {
            return;
        }
        synchronized (transportLock) {
            if (!pair.equals(activePair)) {
                activePair = pair;
                latestWatchAccounts = null;
                latestWatchAccountSync = null;
                transportLock.notifyAll();
            }
        }
    }

    void onTransportReady(UUID epoch) {
        if (epoch == null) {
            return;
        }
        synchronized (transportLock) {
            if (!epoch.equals(activeEpoch)) {
                latestWatchAccounts = null;
                latestWatchAccountSync = null;
            }
            activeEpoch = epoch;
            watchConnected = true;
            transportLock.notifyAll();
        }
    }

    void onTransportDown() {
        List<CompletableFuture<MaterialResult>> drained;
        synchronized (transportLock) {
            watchConnected = false;
            activeEpoch = null;
            latestWatchAccounts = null;
            latestWatchAccountSync = null;
            drained = new ArrayList<>(pendingMaterial.values());
            pendingMaterial.clear();
            transportLock.notifyAll();
        }
        WatchAuthMaterialAwaiter.failDrained(drained, "WATCH_NOT_CONNECTED");
    }

    void onWatchAccountsObserved(WatchAccountsInfoCodec.Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        synchronized (transportLock) {
            if (matchesObservedSessionLocked(snapshot.pair(), snapshot.epoch())) {
                latestWatchAccounts = snapshot;
                transportLock.notifyAll();
            }
        }
    }

    void onWatchAccountSyncObserved(WatchAccountSyncCodec.SyncSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        synchronized (transportLock) {
            if (matchesObservedSessionLocked(snapshot.pair(), snapshot.epoch())) {
                latestWatchAccountSync = snapshot;
                transportLock.notifyAll();
            }
        }
    }

    @Override
    public void onAuthMaterial(
            UUID requestId,
            boolean ok,
            String errorCode,
            WatchAccountsInfoCodec.WatchAkDevice deviceCopy,
            WatchAnisetteCodec.AnisetteData anisetteCopy) {
        MaterialResult result = new MaterialResult(ok, errorCode, deviceCopy, anisetteCopy);
        WatchAuthMaterialAwaiter.completeOrClose(transportLock, pendingMaterial, requestId, result);
    }

    @Override
    public void handlePrivateAccountLine(String rawPayload) {
        if (closed || rawPayload == null || rawPayload.isEmpty() || rawPayload.length() > MAX_BASE64_LEN) {
            return;
        }
        byte[] frame = null;
        try {
            frame = BridgeBase64.decode(rawPayload, BridgeBase64.NO_WRAP);
            try (DesktopAppleAccountIpcCodec.Command cmd = DesktopAppleAccountIpcCodec.decode(frame)) {
                dispatchCommand(cmd);
            }
        } catch (IllegalArgumentException invalid) {
            // Silently drop malformed private TLV command; never log payload.
        } finally {
            BridgeCodecSupport.wipe(frame);
        }
    }

    private void dispatchCommand(DesktopAppleAccountIpcCodec.Command cmd) {
        switch (cmd.action()) {
            case GET_STATUS -> {
                AppleAccountAuthStatusCodec.Snapshot snap = coordinator.snapshot();
                if (snap.revision() == 0L) {
                    coordinator.refreshFromVaultAsync();
                } else {
                    emitStatusSnapshot(snap);
                }
            }
            case BEGIN_SIGN_IN -> {
                byte[] appleId = cmd.appleIdUtf8();
                byte[] password = cmd.passwordUtf8();
                byte[] companionUrlBytes = cmd.companionAnisetteUrlUtf8();
                try {
                    String companionUrl = null;
                    if (companionUrlBytes != null && companionUrlBytes.length > 0
                            && companionUrlBytes.length <= AppleAccountAuthCoordinator.MAX_COMPANION_ANISETTE_URL_LEN) {
                        companionUrl = new String(companionUrlBytes, StandardCharsets.UTF_8);
                    }
                    publishIfRejected(coordinator.beginSignIn(
                            appleId, password, cmd.anisetteMode(), companionUrl));
                } finally {
                    BridgeCodecSupport.wipe(appleId);
                    BridgeCodecSupport.wipe(password);
                    BridgeCodecSupport.wipe(companionUrlBytes);
                }
            }
            case TRIGGER_2FA -> publishIfRejected(coordinator.triggerTwoFactorChallenge());
            case SUBMIT_2FA_CODE -> {
                byte[] code = cmd.twoFactorCodeUtf8();
                try {
                    publishIfRejected(coordinator.submitTwoFactorCode(code));
                } finally {
                    BridgeCodecSupport.wipe(code);
                }
            }
            case REQUEST_SMS_CODE -> {
                Integer phoneId = cmd.phoneId();
                if (phoneId == null) {
                    coordinator.publishRejectedCommandError("INVALID_PHONE_ID");
                } else {
                    publishIfRejected(coordinator.requestSmsCode(phoneId.intValue()));
                }
            }
            case SUBMIT_SMS_CODE -> {
                Integer phoneId = cmd.phoneId();
                byte[] code = cmd.twoFactorCodeUtf8();
                try {
                    if (phoneId == null) {
                        coordinator.publishRejectedCommandError("INVALID_PHONE_ID");
                    } else {
                        publishIfRejected(coordinator.submitSmsCode(phoneId.intValue(), code));
                    }
                } finally {
                    BridgeCodecSupport.wipe(code);
                }
            }
            case CANCEL_SIGN_IN -> coordinator.cancelSignIn();
            case SIGN_OUT -> handleSignOut(cmd.removeFromWatch());
            case SYNC_WATCH_ACCOUNT -> handleSyncWatchAccount(cmd);
            case DELETE_WATCH_ACCOUNT -> handleDeleteWatchAccount(cmd);
            case RESPOND_PROMPT -> handleRespondPrompt(cmd);
            case CANCEL_PROMPT -> handleCancelPrompt(cmd);
        }
    }

    private void publishIfRejected(AppleAccountAuthCoordinator.CommandReceipt receipt) {
        if (!receipt.accepted()) {
            coordinator.publishRejectedCommandError(receipt.errorCode());
        }
    }

    private void handleSignOut(boolean removeFromWatch) {
        if (!removeFromWatch || syncController == null || !isLiveWatchReady()) {
            coordinator.signOut();
            return;
        }
        AppleAccountSignOutSupport.signOutWithPreClearVault(
                coordinator,
                vault::load,
                syncExecutor,
                () -> !closed && syncController != null,
                this::runSequencedRemoveFromWatch);
    }

    private void runSequencedRemoveFromWatch(AppleAccountVaultCodec.VaultRecord vaultCopy) {
        if (vaultCopy == null || syncController == null) {
            return;
        }
        UUID pair;
        UUID epoch;
        List<String> typesToDelete;
        synchronized (transportLock) {
            if (closed || !watchConnected || activePair == null || activeEpoch == null) {
                return;
            }
            pair = activePair;
            epoch = activeEpoch;
            typesToDelete = AppleAccountSignOutSupport.resolveAccountTypesToDelete(latestWatchAccounts);
        }
        for (String accountType : typesToDelete) {
            if (closed) {
                break;
            }
            synchronized (transportLock) {
                if (!watchConnected || !pair.equals(activePair) || !epoch.equals(activeEpoch)) {
                    break;
                }
            }
            sendDeleteAndAwaitCompletion(pair, epoch, vaultCopy, accountType);
        }
    }

    private void sendDeleteAndAwaitCompletion(
            UUID pair,
            UUID epoch,
            AppleAccountVaultCodec.VaultRecord vaultCopy,
            String accountType) {
        long preSendRevision;
        synchronized (transportLock) {
            preSendRevision = (latestWatchAccountSync != null
                    && pair.equals(latestWatchAccountSync.pair())
                    && epoch.equals(latestWatchAccountSync.epoch()))
                    ? latestWatchAccountSync.revision()
                    : 0L;
        }
        long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
        boolean queued = syncController.enqueueDeleteAccount(
                pair, epoch, UUID.randomUUID(), deadlineMs, vaultCopy, accountType, null);
        if (!queued) {
            return;
        }
        long waitDeadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(AppleAccountSignOutSupport.SEQUENCED_DELETE_TIMEOUT_MS);
        synchronized (transportLock) {
            while (!closed && watchConnected && pair.equals(activePair) && epoch.equals(activeEpoch)) {
                if (AppleAccountSignOutSupport.isTerminalSyncUpdate(
                        latestWatchAccountSync, pair, epoch, preSendRevision)) {
                    return;
                }
                long remainingNanos = waitDeadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return;
                }
                long waitMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                try {
                    transportLock.wait(waitMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void handleSyncWatchAccount(DesktopAppleAccountIpcCodec.Command cmd) {
        byte[] rawPasswordCopy = cmd.rawPasswordUtf8();
        boolean handedOff = false;
        try {
            ActiveSession session = activeSessionOrNull();
            if (syncController == null || session == null) {
                return;
            }
            String accountType = cmd.accountType();
            boolean skipInventory = cmd.skipInventoryCheck();
            UUID reqId = resolveRequestId(cmd);
            final byte[] taskRawPwd = rawPasswordCopy;
            handedOff = submitSyncTask(session, reqId, taskRawPwd, true, (pair, epoch, id) -> {
                if (WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)) {
                    return syncController.enqueuePushITunesStore(
                            pair, epoch, id, taskRawPwd, null, skipInventory);
                }
                if (WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
                    return syncController.enqueuePushAppleAccount(
                            pair, epoch, id, taskRawPwd, skipInventory);
                }
                return false;
            });
        } finally {
            if (!handedOff) {
                BridgeCodecSupport.wipe(rawPasswordCopy);
            }
        }
    }

    private void handleDeleteWatchAccount(DesktopAppleAccountIpcCodec.Command cmd) {
        if (syncController == null || cmd.accountType() == null) {
            return;
        }
        ActiveSession session = activeSessionOrNull();
        if (session == null) {
            return;
        }
        String accountType = cmd.accountType();
        UUID reqId = resolveRequestId(cmd);
        if (!WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)
                && !WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                    reqId, session.epoch(), BridgeCommandCodec.Stage.REJECTED));
            return;
        }
        submitSyncTask(session, reqId, null, true, (pair, epoch, id) ->
                syncController.enqueueDeleteAccount(pair, epoch, id, accountType, null));
    }

    private void handleRespondPrompt(DesktopAppleAccountIpcCodec.Command cmd) {
        byte[] credCopy = cmd.credentialUtf8();
        boolean handedOff = false;
        try {
            ActiveSession session = activeSessionOrNull();
            if (syncController == null || session == null
                    || cmd.promptIdn() == null || credCopy == null || credCopy.length == 0) {
                return;
            }
            UUID promptIdn = cmd.promptIdn();
            UUID reqId = resolveRequestId(cmd);
            final byte[] taskCred = credCopy;
            handedOff = submitSyncTask(session, reqId, taskCred, false, (pair, epoch, id) ->
                    syncController.enqueuePromptResponse(pair, epoch, id, promptIdn, taskCred));
        } finally {
            if (!handedOff) {
                BridgeCodecSupport.wipe(credCopy);
            }
        }
    }

    private void handleCancelPrompt(DesktopAppleAccountIpcCodec.Command cmd) {
        if (syncController == null || cmd.promptIdn() == null) {
            return;
        }
        ActiveSession session = activeSessionOrNull();
        if (session == null) {
            return;
        }
        UUID promptIdn = cmd.promptIdn();
        UUID reqId = resolveRequestId(cmd);
        submitSyncTask(session, reqId, null, false, (pair, epoch, id) ->
                syncController.enqueuePromptCancel(pair, epoch, id, promptIdn));
    }

    private ActiveSession activeSessionOrNull() {
        synchronized (transportLock) {
            if (!watchConnected || activePair == null || activeEpoch == null) {
                return null;
            }
            return new ActiveSession(activePair, activeEpoch);
        }
    }

    private boolean matchesObservedSessionLocked(UUID pair, UUID epoch) {
        if (activePair == null) {
            activePair = pair;
        }
        return activePair.equals(pair) && (activeEpoch == null || activeEpoch.equals(epoch));
    }

    private static UUID resolveRequestId(DesktopAppleAccountIpcCodec.Command cmd) {
        return cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID();
    }

    private boolean submitSyncTask(
            ActiveSession session,
            UUID reqId,
            byte[] ownedSecret,
            boolean publishFailedOnException,
            SyncAction action) {
        try {
            syncExecutor.execute(() -> {
                try {
                    if (!action.enqueue(session.pair(), session.epoch(), reqId)) {
                        ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                reqId, session.epoch(), BridgeCommandCodec.Stage.REJECTED));
                    }
                } catch (Exception failure) {
                    if (publishFailedOnException) {
                        ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                reqId, session.epoch(), BridgeCommandCodec.Stage.FAILED));
                    } else if (failure instanceof RuntimeException re) {
                        throw re;
                    }
                } finally {
                    BridgeCodecSupport.wipe(ownedSecret);
                }
            });
            return true;
        } catch (RejectedExecutionException ignored) {
            return false;
        }
    }

    private boolean isLiveWatchReady() {
        synchronized (transportLock) {
            return !closed && outbound != null && watchConnected && activePair != null && activeEpoch != null;
        }
    }

    WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs) throws IOException {
        try (MaterialResult res = fetchMaterialBlocking(timeoutMs, true)) {
            if (res.device == null || res.device.isDestroyed()) {
                throw new IOException("WATCH_ANISETTE_UNAVAILABLE");
            }
            return res.device.copy();
        }
    }

    WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs) throws IOException {
        try (MaterialResult res = fetchMaterialBlocking(timeoutMs, false)) {
            if (res.anisette == null || res.anisette.isDestroyed()) {
                throw new IOException("ANISETTE_FAILED");
            }
            return res.anisette.copy();
        }
    }

    private MaterialResult fetchMaterialBlocking(long timeoutMs, boolean ensureWatchDevice) throws IOException {
        if (outbound == null) {
            throw new IOException("WATCH_NOT_CONNECTED");
        }
        long clampedTimeout = WatchAuthMaterialAwaiter.clampTimeoutMs(timeoutMs);
        long startNanos = System.nanoTime();
        UUID pair;
        UUID epoch;
        boolean needAccountsRefresh;
        synchronized (transportLock) {
            if (closed || !watchConnected || activePair == null || activeEpoch == null) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            pair = activePair;
            epoch = activeEpoch;
            needAccountsRefresh = ensureWatchDevice
                    && (latestWatchAccounts == null || !latestWatchAccounts.watchDevicePresent());
        }

        if (needAccountsRefresh) {
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            UUID.randomUUID(),
                            epoch,
                            BridgeClock.elapsedRealtime() + 30_000L,
                            WatchAccountsInfoCodec.COMMAND_REFRESH),
                    outbound);
            long devWaitBudgetMs = WatchAuthMaterialAwaiter.deviceWaitBudgetMs(clampedTimeout);
            long devDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(devWaitBudgetMs);
            synchronized (transportLock) {
                while (!closed && watchConnected && pair.equals(activePair) && epoch.equals(activeEpoch)) {
                    if (latestWatchAccounts != null && latestWatchAccounts.watchDevicePresent()) {
                        break;
                    }
                    long remNanos = devDeadlineNanos - System.nanoTime();
                    if (remNanos <= 0L) {
                        break;
                    }
                    try {
                        transportLock.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNanos)));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("ANISETTE_TIMEOUT");
                    }
                }
            }
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        long remainingMs = Math.max(1_000L, clampedTimeout - elapsedMs);
        UUID reqId = UUID.randomUUID();
        return WatchAuthMaterialAwaiter.awaitResult(
                transportLock,
                pendingMaterial,
                MAX_PENDING_MATERIAL,
                () -> !closed && watchConnected && epoch.equals(activeEpoch),
                reqId,
                remainingMs,
                () -> {
                    ProtocolHost.queueStructuredRequest(
                            new BridgeCommandCodec.Request(
                                    reqId,
                                    epoch,
                                    BridgeClock.elapsedRealtime() + remainingMs,
                                    WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                            outbound);
                    return true;
                },
                res -> res.ok,
                res -> res.errorCode);
    }

    private void emitStatusSnapshot(AppleAccountAuthStatusCodec.Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        String json = AppleAccountAuthStatusCodec.encodeJson(snapshot);
        System.out.println(AppleAccountAuthStatusCodec.BRIDGE_PREFIX + json);
        System.out.flush();
    }

    @Override
    public void close() {
        List<CompletableFuture<MaterialResult>> drained;
        synchronized (transportLock) {
            closed = true;
            watchConnected = false;
            drained = new ArrayList<>(pendingMaterial.values());
            pendingMaterial.clear();
            transportLock.notifyAll();
        }
        WatchAuthMaterialAwaiter.failDrained(drained, "SESSION_RESET");
        syncExecutor.shutdownNow();
        coordinator.close();
    }
}
