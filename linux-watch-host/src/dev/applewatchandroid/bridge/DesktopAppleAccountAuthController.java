package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
    private static final long SEQUENCED_DELETE_TIMEOUT_MS = 15_000L;
    private static final int MAX_BASE64_LEN = ((DesktopAppleAccountIpcCodec.MAX_FRAME + 2) / 3) * 4;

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
        this(secrets, null, null);
    }

    DesktopAppleAccountAuthController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        this(secrets, outbound, null);
    }

    DesktopAppleAccountAuthController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound,
            AppleGsaHttpClient.HttpTransport testTransport) {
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

        this.coordinator = testTransport != null
                ? new AppleAccountAuthCoordinator(
                        vaultBackend, watchProvider, this::emitStatusSnapshot,
                        testTransport, System::currentTimeMillis, new java.security.SecureRandom())
                : new AppleAccountAuthCoordinator(
                        vaultBackend, watchProvider, this::emitStatusSnapshot);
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
        failDrainedMaterial(drained, "WATCH_NOT_CONNECTED");
    }

    void onWatchAccountsObserved(WatchAccountsInfoCodec.Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        synchronized (transportLock) {
            if (activePair == null) {
                activePair = snapshot.pair();
            }
            if (activePair.equals(snapshot.pair())
                    && (activeEpoch == null || activeEpoch.equals(snapshot.epoch()))) {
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
            if (activePair == null) {
                activePair = snapshot.pair();
            }
            if (activePair.equals(snapshot.pair())
                    && (activeEpoch == null || activeEpoch.equals(snapshot.epoch()))) {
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
        CompletableFuture<MaterialResult> future;
        synchronized (transportLock) {
            future = requestId == null ? null : pendingMaterial.remove(requestId);
        }
        if (future == null || !future.complete(result)) {
            result.close();
        }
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
            wipe(frame);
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
                    AppleAccountAuthCoordinator.CommandReceipt receipt =
                            coordinator.beginSignIn(appleId, password, cmd.anisetteMode(), companionUrl);
                    if (!receipt.accepted()) {
                        coordinator.publishRejectedCommandError(receipt.errorCode());
                    }
                } finally {
                    wipe(appleId);
                    wipe(password);
                    wipe(companionUrlBytes);
                }
            }
            case TRIGGER_2FA -> {
                AppleAccountAuthCoordinator.CommandReceipt receipt = coordinator.triggerTwoFactorChallenge();
                if (!receipt.accepted()) {
                    coordinator.publishRejectedCommandError(receipt.errorCode());
                }
            }
            case SUBMIT_2FA_CODE -> {
                byte[] code = cmd.twoFactorCodeUtf8();
                try {
                    AppleAccountAuthCoordinator.CommandReceipt receipt = coordinator.submitTwoFactorCode(code);
                    if (!receipt.accepted()) {
                        coordinator.publishRejectedCommandError(receipt.errorCode());
                    }
                } finally {
                    wipe(code);
                }
            }
            case REQUEST_SMS_CODE -> {
                Integer phoneId = cmd.phoneId();
                if (phoneId == null) {
                    coordinator.publishRejectedCommandError("INVALID_PHONE_ID");
                } else {
                    AppleAccountAuthCoordinator.CommandReceipt receipt =
                            coordinator.requestSmsCode(phoneId.intValue());
                    if (!receipt.accepted()) {
                        coordinator.publishRejectedCommandError(receipt.errorCode());
                    }
                }
            }
            case SUBMIT_SMS_CODE -> {
                Integer phoneId = cmd.phoneId();
                byte[] code = cmd.twoFactorCodeUtf8();
                try {
                    if (phoneId == null) {
                        coordinator.publishRejectedCommandError("INVALID_PHONE_ID");
                    } else {
                        AppleAccountAuthCoordinator.CommandReceipt receipt =
                                coordinator.submitSmsCode(phoneId.intValue(), code);
                        if (!receipt.accepted()) {
                            coordinator.publishRejectedCommandError(receipt.errorCode());
                        }
                    }
                } finally {
                    wipe(code);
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

    private void handleSignOut(boolean removeFromWatch) {
        if (!removeFromWatch || syncController == null || !isLiveWatchReady()) {
            coordinator.signOut();
            return;
        }
        final java.util.concurrent.atomic.AtomicReference<AppleAccountVaultCodec.VaultRecord> capturedVault =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Synchronously cancels any active auth session, clears persistent vault in coordinator
        // FIFO generation order (never aborting or wiping a newer beginSignIn()), and hands the
        // pre-clear vault copy off to syncExecutor for sequenced Watch account deletes.
        AppleAccountAuthCoordinator.CommandReceipt receipt = coordinator.signOut(
                () -> {
                    try {
                        capturedVault.set(vault.load());
                    } catch (Exception ignored) {
                        capturedVault.set(null);
                    }
                },
                () -> {
                    AppleAccountVaultCodec.VaultRecord vaultCopy = capturedVault.getAndSet(null);
                    if (vaultCopy == null) {
                        return;
                    }
                    boolean handedOff = false;
                    try {
                        if (!closed && syncController != null) {
                            syncExecutor.execute(() -> {
                                try (AppleAccountVaultCodec.VaultRecord owned = vaultCopy) {
                                    runSequencedRemoveFromWatch(owned);
                                }
                            });
                            handedOff = true;
                        }
                    } catch (RejectedExecutionException shutdown) {
                        // Closing; vaultCopy closed below.
                    } finally {
                        if (!handedOff) {
                            vaultCopy.close();
                        }
                    }
                });
        if (!receipt.accepted()) {
            AppleAccountVaultCodec.VaultRecord leaked = capturedVault.getAndSet(null);
            if (leaked != null) {
                leaked.close();
            }
        }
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
            typesToDelete = resolveAccountTypesToDeleteLocked();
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

    private List<String> resolveAccountTypesToDeleteLocked() {
        List<String> targets = new ArrayList<>(2);
        if (latestWatchAccounts != null) {
            boolean hasItunes = false;
            boolean hasApple = false;
            for (WatchAccountsInfoCodec.AccountSummary entry : latestWatchAccounts.accounts()) {
                if (WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(entry.type())) {
                    hasItunes = true;
                } else if (WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(entry.type())) {
                    hasApple = true;
                }
            }
            if (hasItunes) {
                targets.add(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE);
            }
            if (hasApple) {
                targets.add(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT);
            }
            return targets;
        }
        targets.add(WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE);
        targets.add(WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT);
        return targets;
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
        long waitDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SEQUENCED_DELETE_TIMEOUT_MS);
        synchronized (transportLock) {
            while (!closed && watchConnected && pair.equals(activePair) && epoch.equals(activeEpoch)) {
                if (latestWatchAccountSync != null
                        && pair.equals(latestWatchAccountSync.pair())
                        && epoch.equals(latestWatchAccountSync.epoch())
                        && latestWatchAccountSync.revision() > preSendRevision
                        && latestWatchAccountSync.state() != WatchAccountSyncCodec.SyncState.SYNCING) {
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
            if (syncController == null) {
                return;
            }
            String accountType = cmd.accountType();
            boolean skipInventory = cmd.skipInventoryCheck();
            UUID reqId = cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID();
            UUID pair;
            UUID epoch;
            synchronized (transportLock) {
                pair = activePair;
                epoch = activeEpoch;
                if (!watchConnected || pair == null || epoch == null) {
                    return;
                }
            }
            final byte[] taskRawPwd = rawPasswordCopy;
            try {
                syncExecutor.execute(() -> {
                    try {
                        boolean queued;
                        if (WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)) {
                            queued = syncController.enqueuePushITunesStore(
                                    pair, epoch, reqId, taskRawPwd, null, skipInventory);
                        } else if (WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
                            queued = syncController.enqueuePushAppleAccount(
                                    pair, epoch, reqId, taskRawPwd, skipInventory);
                        } else {
                            queued = false;
                        }
                        if (!queued) {
                            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                    reqId, epoch, BridgeCommandCodec.Stage.REJECTED));
                        }
                    } catch (Exception failure) {
                        ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                reqId, epoch, BridgeCommandCodec.Stage.FAILED));
                    } finally {
                        wipe(taskRawPwd);
                    }
                });
                handedOff = true;
            } catch (RejectedExecutionException ignored) {
                // Closing.
            }
        } finally {
            if (!handedOff) {
                wipe(rawPasswordCopy);
            }
        }
    }

    private void handleDeleteWatchAccount(DesktopAppleAccountIpcCodec.Command cmd) {
        if (syncController == null || cmd.accountType() == null) {
            return;
        }
        String accountType = cmd.accountType();
        UUID reqId = cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID();
        UUID pair;
        UUID epoch;
        synchronized (transportLock) {
            pair = activePair;
            epoch = activeEpoch;
            if (!watchConnected || pair == null || epoch == null) {
                return;
            }
        }
        if (!WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)
                && !WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType)) {
            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                    reqId, epoch, BridgeCommandCodec.Stage.REJECTED));
            return;
        }
        try {
            syncExecutor.execute(() -> {
                try {
                    if (!syncController.enqueueDeleteAccount(pair, epoch, reqId, accountType, null)) {
                        ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                reqId, epoch, BridgeCommandCodec.Stage.REJECTED));
                    }
                } catch (Exception failure) {
                    ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                            reqId, epoch, BridgeCommandCodec.Stage.FAILED));
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Closing.
        }
    }

    private void handleRespondPrompt(DesktopAppleAccountIpcCodec.Command cmd) {
        byte[] credCopy = cmd.credentialUtf8();
        boolean handedOff = false;
        try {
            if (syncController == null || cmd.promptIdn() == null || credCopy == null || credCopy.length == 0) {
                return;
            }
            UUID promptIdn = cmd.promptIdn();
            UUID reqId = cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID();
            UUID pair;
            UUID epoch;
            synchronized (transportLock) {
                pair = activePair;
                epoch = activeEpoch;
                if (!watchConnected || pair == null || epoch == null) {
                    return;
                }
            }
            final byte[] taskCred = credCopy;
            try {
                syncExecutor.execute(() -> {
                    try {
                        if (!syncController.enqueuePromptResponse(pair, epoch, reqId, promptIdn, taskCred)) {
                            ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                                    reqId, epoch, BridgeCommandCodec.Stage.REJECTED));
                        }
                    } finally {
                        wipe(taskCred);
                    }
                });
                handedOff = true;
            } catch (RejectedExecutionException ignored) {
                // Closing.
            }
        } finally {
            if (!handedOff) {
                wipe(credCopy);
            }
        }
    }

    private void handleCancelPrompt(DesktopAppleAccountIpcCodec.Command cmd) {
        if (syncController == null || cmd.promptIdn() == null) {
            return;
        }
        UUID promptIdn = cmd.promptIdn();
        UUID reqId = cmd.requestId() != null ? cmd.requestId() : UUID.randomUUID();
        UUID pair;
        UUID epoch;
        synchronized (transportLock) {
            pair = activePair;
            epoch = activeEpoch;
            if (!watchConnected || pair == null || epoch == null) {
                return;
            }
        }
        try {
            syncExecutor.execute(() -> {
                if (!syncController.enqueuePromptCancel(pair, epoch, reqId, promptIdn)) {
                    ProtocolHost.publishCommandStatus(new BridgeCommandCodec.Status(
                            reqId, epoch, BridgeCommandCodec.Stage.REJECTED));
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Closing.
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
        long clampedTimeout = Math.max(1_000L, Math.min(timeoutMs, 60_000L));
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
            long devWaitBudgetMs = Math.min(15_000L, Math.max(1_000L, clampedTimeout / 2L));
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
        CompletableFuture<MaterialResult> future = new CompletableFuture<>();
        synchronized (transportLock) {
            if (closed || !watchConnected || !epoch.equals(activeEpoch)) {
                throw new IOException("WATCH_NOT_CONNECTED");
            }
            if (pendingMaterial.size() >= MAX_PENDING_MATERIAL) {
                throw new IOException("ANISETTE_BUSY");
            }
            pendingMaterial.put(reqId, future);
        }

        MaterialResult acquired = null;
        boolean handedOff = false;
        try {
            ProtocolHost.queueStructuredRequest(
                    new BridgeCommandCodec.Request(
                            reqId,
                            epoch,
                            BridgeClock.elapsedRealtime() + remainingMs,
                            WatchAccountsInfoCodec.COMMAND_FETCH_AUTH_MATERIAL),
                    outbound);
            acquired = future.get(remainingMs, TimeUnit.MILLISECONDS);
            if (acquired == null) {
                throw new IOException("ANISETTE_FAILED");
            }
            if (!acquired.ok) {
                String err = acquired.errorCode != null ? acquired.errorCode : "ANISETTE_FAILED";
                throw new IOException(err);
            }
            handedOff = true;
            return acquired;
        } catch (TimeoutException timeout) {
            throw new IOException("ANISETTE_TIMEOUT");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("ANISETTE_TIMEOUT");
        } catch (ExecutionException exec) {
            Throwable cause = exec.getCause();
            if (cause instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("WATCH_ANISETTE_UNAVAILABLE");
        } finally {
            synchronized (transportLock) {
                pendingMaterial.remove(reqId);
            }
            if (!handedOff) {
                if (acquired != null) {
                    acquired.close();
                }
                future.cancel(false);
                if (future.isDone() && !future.isCompletedExceptionally()) {
                    MaterialResult leftover = future.getNow(null);
                    if (leftover != null && leftover != acquired) {
                        leftover.close();
                    }
                }
            }
        }
    }

    private void emitStatusSnapshot(AppleAccountAuthStatusCodec.Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        String json = AppleAccountAuthStatusCodec.encodeJson(snapshot);
        System.out.println(AppleAccountAuthStatusCodec.BRIDGE_PREFIX + json);
        System.out.flush();
    }

    private static void failDrainedMaterial(
            List<CompletableFuture<MaterialResult>> drained, String reason) {
        if (drained.isEmpty()) {
            return;
        }
        IOException err = new IOException(reason);
        for (CompletableFuture<MaterialResult> f : drained) {
            if (f.isDone() && !f.isCompletedExceptionally()) {
                MaterialResult m = f.getNow(null);
                if (m != null) {
                    m.close();
                }
            } else {
                f.completeExceptionally(err);
            }
        }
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
        failDrainedMaterial(drained, "SESSION_RESET");
        syncExecutor.shutdownNow();
        coordinator.close();
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
