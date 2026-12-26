package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.Messenger;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Phase A4 Apple Account companion auth, live Watch Accounts ({@code NSSAccountsInfo}), and
 * Watch Account Sync ({@code accountssync}) IPC handler for {@link CompanionBridgeService}.
 *
 * <p>Every Binder {@code COMMAND} returns in {@code < 50 ms}; vault I/O, GSA SRP/HSA2 network
 * calls, and sequenced Watch account sync/delete commands run off the main thread. Sensitive
 * {@code byte[]} arguments are wiped unconditionally in {@code finally}. Strictly Android API 33
 * compatible.</p>
 */
final class AppleAccountCompanionIpcHandler implements AutoCloseable {
    private static final long SEQUENCED_DELETE_TIMEOUT_MS = 15_000L;

    @FunctionalInterface
    interface ReplySender {
        void send(Messenger replyTo, Bundle payload);
    }

    private final AppleAccountVaultStore vaultStore;
    private final AppleAccountAuthCoordinator coordinator;
    private final ExecutorService syncExecutor;
    private final BooleanSupplier destroyed;
    private final ReplySender replySender;

    AppleAccountCompanionIpcHandler(
            Context context,
            BooleanSupplier destroyed,
            ReplySender replySender,
            Runnable statePublisher) {
        this.vaultStore = new AppleAccountVaultStore(context);
        this.destroyed = destroyed;
        this.replySender = replySender;
        this.syncExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "apple-account-watch-sync");
            thread.setDaemon(true);
            return thread;
        });
        AppleAccountAuthCoordinator.VaultBackend backend = new AppleAccountAuthCoordinator.VaultBackend() {
            @Override
            public AppleAccountVaultCodec.VaultRecord load() throws Exception {
                return vaultStore.load();
            }

            @Override
            public void save(AppleAccountVaultCodec.VaultRecord record) throws Exception {
                vaultStore.save(record);
            }

            @Override
            public void clear() throws Exception {
                vaultStore.clear();
            }
        };
        AppleAccountAuthCoordinator.WatchMaterialProvider watchProvider =
                new AppleAccountAuthCoordinator.WatchMaterialProvider() {
                    @Override
                    public boolean isWatchConnected() {
                        return OperationalWatchService.isConnected();
                    }

                    @Override
                    public WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs)
                            throws IOException {
                        return OperationalWatchService.fetchWatchAkDeviceBlocking(timeoutMs);
                    }

                    @Override
                    public WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs)
                            throws IOException {
                        return OperationalWatchService.fetchFreshWatchAnisetteBlocking(timeoutMs);
                    }
                };
        this.coordinator = new AppleAccountAuthCoordinator(
                backend,
                watchProvider,
                snapshot -> {
                    if (!destroyed.getAsBoolean() && statePublisher != null) {
                        statePublisher.run();
                    }
                });
        this.coordinator.refreshFromVaultAsync();
    }

    boolean tryHandleDirectCommand(String method, Bundle data, String requestId, Messenger replyTo) {
        if (method == null) {
            return false;
        }
        return switch (method) {
            case "getAppleAccountState" -> {
                handleGetAppleAccountState(requestId, replyTo);
                yield true;
            }
            case "getWatchAccounts" -> {
                handleGetWatchAccounts(requestId, replyTo);
                yield true;
            }
            case "getWatchAccountSync" -> {
                handleGetWatchAccountSync(requestId, replyTo);
                yield true;
            }
            case "refreshWatchAccounts" -> {
                handleRefreshWatchAccounts(data, requestId, replyTo);
                yield true;
            }
            case "refreshWatchAnisette" -> {
                handleRefreshWatchAnisette(data, requestId, replyTo);
                yield true;
            }
            case "appleAccountBeginSignIn" -> {
                handleBeginSignIn(data, requestId, replyTo);
                yield true;
            }
            case "appleAccountTriggerTwoFactor" -> {
                sendReceipt(requestId, replyTo, coordinator.triggerTwoFactorChallenge());
                yield true;
            }
            case "appleAccountSubmitTwoFactorCode" -> {
                handleSubmitTwoFactorCode(data, requestId, replyTo);
                yield true;
            }
            case "appleAccountRequestSmsCode" -> {
                handleRequestSmsCode(data, requestId, replyTo);
                yield true;
            }
            case "appleAccountSubmitSmsCode" -> {
                handleSubmitSmsCode(data, requestId, replyTo);
                yield true;
            }
            case "appleAccountCancelSignIn" -> {
                sendReceipt(requestId, replyTo, coordinator.cancelSignIn());
                yield true;
            }
            case "appleAccountSignOut" -> {
                handleSignOut(data, requestId, replyTo);
                yield true;
            }
            case "syncWatchAppleAccount" -> {
                handleSyncWatchAppleAccount(data, requestId, replyTo);
                yield true;
            }
            case "deleteWatchAppleAccount" -> {
                handleDeleteWatchAppleAccount(data, requestId, replyTo);
                yield true;
            }
            case "respondWatchAccountPrompt" -> {
                handleRespondWatchAccountPrompt(data, requestId, replyTo);
                yield true;
            }
            case "cancelWatchAccountPrompt" -> {
                handleCancelWatchAccountPrompt(data, requestId, replyTo);
                yield true;
            }
            default -> false;
        };
    }

    void appendState(
            Bundle state,
            BridgeIpcDispatcher dispatcher,
            boolean connected,
            String pair,
            UUID epoch) {
        AppleAccountAuthStatusCodec.Snapshot snap = coordinator.snapshot();
        state.putLong("appleAccountRevision", snap.revision());
        state.putLong("appleAccountUpdatedAt", snap.updatedAtMs());
        state.putString("appleAccountPhase", snap.phase().name());
        state.putBoolean("appleAccountSignedIn", snap.signedIn());

        boolean hasPendingPrompt = false;
        if (connected && pair != null && epoch != null) {
            try {
                UUID pairUuid = UUID.fromString(pair);
                WatchAccountsInfoCodec.Snapshot accounts = dispatcher.watchAccounts(pairUuid, epoch);
                if (accounts != null) {
                    state.putLong("watchAccountsRevision", accounts.revision());
                    state.putLong("watchAccountsObservedAt", accounts.observedAtMs());
                    state.putString("watchAccountsPair", accounts.pair().toString());
                    state.putString("watchAccountsEpoch", accounts.epoch().toString());
                }
                WatchAccountSyncCodec.SyncSnapshot sync = dispatcher.watchAccountSync(pairUuid, epoch);
                if (sync != null) {
                    state.putLong("watchAccountSyncRevision", sync.revision());
                    state.putLong("watchAccountSyncObservedAt", sync.observedAtMs());
                    state.putString("watchAccountSyncState", sync.state().name());
                    state.putString("watchAccountSyncPair", sync.pair().toString());
                    state.putString("watchAccountSyncEpoch", sync.epoch().toString());
                    hasPendingPrompt = sync.state() == WatchAccountSyncCodec.SyncState.PROMPT_PENDING
                            && sync.pendingPromptIdn() != null;
                }
            } catch (IllegalArgumentException ignored) {
                // Ignore invalid pair string defensively.
            }
        }
        state.putBoolean("appleAccountHasPendingPrompt", hasPendingPrompt);
    }

    void onPairingForgottenSync() {
        coordinator.onPairingForgottenSync();
    }

    @Override
    public void close() {
        syncExecutor.shutdownNow();
        coordinator.close();
    }

    // -------------------------------------------------------------------------
    // Direct IPC Handlers
    // -------------------------------------------------------------------------

    private void handleGetAppleAccountState(String requestId, Messenger replyTo) {
        AppleAccountAuthStatusCodec.Snapshot snap = coordinator.snapshot();
        byte[] utf8 = null;
        try {
            utf8 = AppleAccountAuthStatusCodec.encodeUtf8(snap);
            Bundle result = response(requestId, "OK");
            result.putByteArray("appleAccountUtf8", utf8);
            result.putLong("appleAccountRevision", snap.revision());
            result.putLong("appleAccountUpdatedAt", snap.updatedAtMs());
            replySender.send(replyTo, result);
        } finally {
            wipe(utf8);
        }
    }

    private void handleGetWatchAccounts(String requestId, Messenger replyTo) {
        WatchAccountsInfoCodec.Snapshot live = queryLiveWatchAccounts();
        byte[] utf8 = null;
        try {
            Bundle result = response(requestId, "OK");
            if (live != null) {
                utf8 = WatchAccountsInfoCodec.encodeUtf8(live);
                result.putBoolean("watchAccountsLive", true);
                result.putByteArray("watchAccountsUtf8", utf8);
                result.putLong("watchAccountsRevision", live.revision());
                result.putLong("watchAccountsObservedAt", live.observedAtMs());
            } else {
                result.putBoolean("watchAccountsLive", false);
            }
            replySender.send(replyTo, result);
        } finally {
            wipe(utf8);
        }
    }

    private void handleGetWatchAccountSync(String requestId, Messenger replyTo) {
        WatchAccountSyncCodec.SyncSnapshot live = queryLiveWatchAccountSync();
        byte[] utf8 = null;
        try {
            Bundle result = response(requestId, "OK");
            if (live != null) {
                utf8 = WatchAccountSyncCodec.encodeUtf8(live);
                result.putBoolean("watchAccountSyncLive", true);
                result.putByteArray("watchAccountSyncUtf8", utf8);
                result.putLong("watchAccountSyncRevision", live.revision());
                result.putLong("watchAccountSyncObservedAt", live.observedAtMs());
            } else {
                result.putBoolean("watchAccountSyncLive", false);
            }
            replySender.send(replyTo, result);
        } finally {
            wipe(utf8);
        }
    }

    private void handleRefreshWatchAccounts(Bundle data, String requestId, Messenger replyTo) {
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        UUID reqId = OperationalWatchService.requestWatchAccountsRefresh(session.epoch());
        if (reqId != null) {
            replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "WATCH_NOT_CONNECTED"));
        }
    }

    private void handleRefreshWatchAnisette(Bundle data, String requestId, Messenger replyTo) {
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        UUID reqId = OperationalWatchService.requestWatchAnisetteRefresh(session.epoch());
        if (reqId != null) {
            replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "WATCH_NOT_CONNECTED"));
        }
    }

    private void handleBeginSignIn(Bundle data, String requestId, Messenger replyTo) {
        byte[] appleIdUtf8 = data.getByteArray("appleIdUtf8");
        byte[] passwordUtf8 = data.getByteArray("passwordUtf8");
        String anisetteMode = data.getString("anisetteMode");
        String companionAnisetteUrl = data.getString("companionAnisetteUrl");
        try {
            AppleAccountAuthCoordinator.CommandReceipt receipt = coordinator.beginSignIn(
                    appleIdUtf8, passwordUtf8, anisetteMode, companionAnisetteUrl);
            sendReceipt(requestId, replyTo, receipt);
        } finally {
            wipe(appleIdUtf8);
            wipe(passwordUtf8);
            data.remove("appleIdUtf8");
            data.remove("passwordUtf8");
            data.remove("companionAnisetteUrl");
        }
    }

    private void handleSubmitTwoFactorCode(Bundle data, String requestId, Messenger replyTo) {
        byte[] codeUtf8 = data.getByteArray("twoFactorCodeUtf8");
        try {
            sendReceipt(requestId, replyTo, coordinator.submitTwoFactorCode(codeUtf8));
        } finally {
            wipe(codeUtf8);
            data.remove("twoFactorCodeUtf8");
        }
    }

    private void handleRequestSmsCode(Bundle data, String requestId, Messenger replyTo) {
        if (!data.containsKey("phoneId")) {
            replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_PHONE_ID"));
            return;
        }
        int phoneId = data.getInt("phoneId", -1);
        sendReceipt(requestId, replyTo, coordinator.requestSmsCode(phoneId));
    }

    private void handleSubmitSmsCode(Bundle data, String requestId, Messenger replyTo) {
        byte[] codeUtf8 = data.getByteArray("twoFactorCodeUtf8");
        try {
            if (!data.containsKey("phoneId")) {
                replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_PHONE_ID"));
                return;
            }
            int phoneId = data.getInt("phoneId", -1);
            sendReceipt(requestId, replyTo, coordinator.submitSmsCode(phoneId, codeUtf8));
        } finally {
            wipe(codeUtf8);
            data.remove("twoFactorCodeUtf8");
        }
    }

    private void handleSignOut(Bundle data, String requestId, Messenger replyTo) {
        boolean removeFromWatch = data.getBoolean("removeFromWatch", false);
        if (!removeFromWatch) {
            sendReceipt(requestId, replyTo, coordinator.signOut());
            return;
        }
        if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            return;
        }
        final java.util.concurrent.atomic.AtomicReference<AppleAccountVaultCodec.VaultRecord> capturedVault =
                new java.util.concurrent.atomic.AtomicReference<>();
        // Synchronously cancels any in-flight auth session, clears the persistent vault in
        // coordinator FIFO generation order (never aborting or wiping a newer beginSignIn()),
        // and hands the pre-clear vault copy off to syncExecutor for sequenced Watch deletes.
        AppleAccountAuthCoordinator.CommandReceipt receipt = coordinator.signOut(
                () -> {
                    try {
                        capturedVault.set(vaultStore.load());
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
                        syncExecutor.execute(() -> {
                            try (AppleAccountVaultCodec.VaultRecord owned = vaultCopy) {
                                runSequencedRemoveFromWatch(owned);
                            }
                        });
                        handedOff = true;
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
        sendReceipt(requestId, replyTo, receipt);
    }

    private void runSequencedRemoveFromWatch(AppleAccountVaultCodec.VaultRecord vaultCopy) {
        if (vaultCopy == null || !OperationalWatchService.isConnected()) {
            return;
        }
        String pairText = OperationalWatchService.currentPairing();
        UUID epoch = OperationalWatchService.readyEpoch();
        if (pairText == null || epoch == null) {
            return;
        }
        UUID pair;
        try {
            pair = UUID.fromString(pairText);
        } catch (IllegalArgumentException bad) {
            return;
        }

        List<String> typesToDelete = resolveAccountTypesToDeleteOnWatch(pair, epoch);
        for (String accountType : typesToDelete) {
            if (destroyed.getAsBoolean()
                    || !OperationalWatchService.isConnected()
                    || !epoch.equals(OperationalWatchService.readyEpoch())) {
                break;
            }
            sendDeleteAndAwaitCompletion(pair, epoch, vaultCopy, accountType);
        }
    }

    private static List<String> resolveAccountTypesToDeleteOnWatch(UUID pair, UUID epoch) {
        WatchAccountsInfoCodec.Snapshot accounts =
                BridgeIpcDispatcher.getInstance().watchAccounts(pair, epoch);
        List<String> targets = new ArrayList<>(2);
        if (accounts != null) {
            boolean hasItunes = false;
            boolean hasApple = false;
            for (WatchAccountsInfoCodec.AccountSummary entry : accounts.accounts()) {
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

    private static void sendDeleteAndAwaitCompletion(
            UUID pair,
            UUID epoch,
            AppleAccountVaultCodec.VaultRecord vaultCopy,
            String accountType) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        WatchAccountSyncCodec.SyncSnapshot before = dispatcher.watchAccountSync(pair, epoch);
        long preSendRevision = before == null ? 0L : before.revision();
        CountDownLatch latch = new CountDownLatch(1);
        BridgeIpcDispatcher.OnWatchAccountSyncListener listener = () -> {
            WatchAccountSyncCodec.SyncSnapshot cur = dispatcher.watchAccountSync(pair, epoch);
            if (cur != null
                    && cur.revision() > preSendRevision
                    && cur.state() != WatchAccountSyncCodec.SyncState.SYNCING) {
                latch.countDown();
            }
        };
        dispatcher.addWatchAccountSyncListener(listener);
        try {
            boolean queued = OperationalWatchService.deleteAccountFromWatchWithRecord(
                    vaultCopy, accountType, null, UUID.randomUUID());
            if (!queued) {
                return;
            }
            WatchAccountSyncCodec.SyncSnapshot immediate = dispatcher.watchAccountSync(pair, epoch);
            if (immediate != null
                    && immediate.revision() > preSendRevision
                    && immediate.state() != WatchAccountSyncCodec.SyncState.SYNCING) {
                return;
            }
            latch.await(SEQUENCED_DELETE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            dispatcher.removeWatchAccountSyncListener(listener);
        }
    }

    private void handleSyncWatchAppleAccount(Bundle data, String requestId, Messenger replyTo) {
        byte[] rawPassword = data.getByteArray("rawPasswordUtf8");
        byte[] rawPasswordCopy = null;
        boolean handedOff = false;
        try {
            String accountType = data.getString("accountType");
            boolean skipInventoryCheck = data.getBoolean("skipInventoryCheck", false);
            if (!isSupportedWatchSyncAccountType(accountType)) {
                replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_ACCOUNT_TYPE"));
                return;
            }
            ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
            if (session == null) {
                return;
            }
            if (!coordinator.snapshot().signedIn()) {
                replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "NOT_SIGNED_IN"));
                return;
            }
            if (rawPassword != null && rawPassword.length > 0) {
                if (rawPassword.length > WatchAccountSyncCodec.MAX_FIELD_BYTES
                        || !WatchAccountsInfoCodec.isValidUtf8(rawPassword, 0, rawPassword.length)) {
                    replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_ARGUMENT"));
                    return;
                }
                rawPasswordCopy = rawPassword.clone();
            }
            if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
                replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
                return;
            }
            final byte[] taskRawPassword = rawPasswordCopy;
            final UUID syncReqId = UUID.fromString(requestId);
            try {
                syncExecutor.execute(() -> {
                    try {
                        if (!session.pair().equals(OperationalWatchService.currentPairing())
                                || !session.epoch().equals(OperationalWatchService.readyEpoch())) {
                            return;
                        }
                        OperationalWatchService.pushSignedInAccountToWatch(
                                accountType, taskRawPassword, null, skipInventoryCheck, syncReqId);
                    } finally {
                        wipe(taskRawPassword);
                    }
                });
                handedOff = true;
                replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
            } catch (RejectedExecutionException shutdown) {
                replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            }
        } finally {
            wipe(rawPassword);
            data.remove("rawPasswordUtf8");
            if (!handedOff) {
                wipe(rawPasswordCopy);
            }
        }
    }

    private void handleDeleteWatchAppleAccount(Bundle data, String requestId, Messenger replyTo) {
        String accountType = data.getString("accountType");
        if (!isSupportedWatchSyncAccountType(accountType)) {
            replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_ACCOUNT_TYPE"));
            return;
        }
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        if (!coordinator.snapshot().signedIn()) {
            replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "NOT_SIGNED_IN"));
            return;
        }
        if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            return;
        }
        final UUID delReqId = UUID.fromString(requestId);
        try {
            syncExecutor.execute(() -> {
                if (!session.pair().equals(OperationalWatchService.currentPairing())
                        || !session.epoch().equals(OperationalWatchService.readyEpoch())) {
                    return;
                }
                OperationalWatchService.deleteSignedInAccountFromWatch(accountType, null, delReqId);
            });
            replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
        } catch (RejectedExecutionException shutdown) {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
        }
    }

    private void handleRespondWatchAccountPrompt(Bundle data, String requestId, Messenger replyTo) {
        byte[] cred = data.getByteArray("credentialUtf8");
        byte[] credCopy = null;
        boolean handedOff = false;
        try {
            String rawPromptIdn = data.getString("promptIdn");
            if (rawPromptIdn == null || !BridgeCodecSupport.isCanonicalUuid(rawPromptIdn)) {
                replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_PROMPT_ID"));
                return;
            }
            if (cred == null || cred.length == 0
                    || cred.length > WatchAccountSyncCodec.MAX_FIELD_BYTES
                    || !WatchAccountsInfoCodec.isValidUtf8(cred, 0, cred.length)) {
                replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_CREDENTIAL"));
                return;
            }
            ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
            if (session == null) {
                return;
            }
            if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
                replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
                return;
            }
            credCopy = cred.clone();
            final UUID promptUuid = UUID.fromString(rawPromptIdn);
            final UUID reqUuid = UUID.fromString(requestId);
            final byte[] taskCred = credCopy;
            try {
                syncExecutor.execute(() -> {
                    try {
                        if (!session.pair().equals(OperationalWatchService.currentPairing())
                                || !session.epoch().equals(OperationalWatchService.readyEpoch())) {
                            return;
                        }
                        OperationalWatchService.respondWatchAccountPrompt(promptUuid, taskCred, reqUuid);
                    } finally {
                        wipe(taskCred);
                    }
                });
                handedOff = true;
                replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
            } catch (RejectedExecutionException shutdown) {
                replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            }
        } finally {
            wipe(cred);
            data.remove("credentialUtf8");
            if (!handedOff) {
                wipe(credCopy);
            }
        }
    }

    private void handleCancelWatchAccountPrompt(Bundle data, String requestId, Messenger replyTo) {
        String rawPromptIdn = data.getString("promptIdn");
        if (rawPromptIdn == null || !BridgeCodecSupport.isCanonicalUuid(rawPromptIdn)) {
            replySender.send(replyTo, asyncReceipt(requestId, "REJECTED", false, "INVALID_PROMPT_ID"));
            return;
        }
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            return;
        }
        final UUID promptUuid = UUID.fromString(rawPromptIdn);
        final UUID reqUuid = UUID.fromString(requestId);
        try {
            syncExecutor.execute(() -> {
                if (!session.pair().equals(OperationalWatchService.currentPairing())
                        || !session.epoch().equals(OperationalWatchService.readyEpoch())) {
                    return;
                }
                OperationalWatchService.cancelWatchAccountPrompt(promptUuid, reqUuid);
            });
            replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
        } catch (RejectedExecutionException shutdown) {
            replySender.send(replyTo, asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private record ValidatedWatchSession(String pair, UUID epoch) { }

    static boolean isSupportedWatchSyncAccountType(String accountType) {
        return WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)
                || WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType);
    }

    @SuppressWarnings("deprecation")
    static String validateOptionalWatchSession(
            Bundle data,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (!connected || currentPair == null || currentEpoch == null) {
            return "WATCH_NOT_CONNECTED";
        }
        if (data != null) {
            if (data.containsKey("pairId")) {
                Object rawPair = data.get("pairId");
                if (rawPair != null) {
                    if (!(rawPair instanceof String reqPair)
                            || !BridgeCodecSupport.isCanonicalUuid(reqPair)
                            || !reqPair.equals(currentPair)) {
                        return "SESSION_MISMATCH";
                    }
                }
            }
            if (data.containsKey("epoch")) {
                Object rawEpoch = data.get("epoch");
                if (rawEpoch != null) {
                    if (!(rawEpoch instanceof String reqEpoch)
                            || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                            || !reqEpoch.equals(currentEpoch.toString())) {
                        return "SESSION_MISMATCH";
                    }
                }
            }
        }
        return null;
    }

    static String validateOptionalWatchSessionStrings(
            String reqPair,
            String reqEpoch,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (!connected || currentPair == null || currentEpoch == null) {
            return "WATCH_NOT_CONNECTED";
        }
        if (reqPair != null
                && (!BridgeCodecSupport.isCanonicalUuid(reqPair) || !reqPair.equals(currentPair))) {
            return "SESSION_MISMATCH";
        }
        if (reqEpoch != null
                && (!BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                        || !reqEpoch.equals(currentEpoch.toString()))) {
            return "SESSION_MISMATCH";
        }
        return null;
    }

    private ValidatedWatchSession requireLiveWatchSession(
            Bundle data, String requestId, Messenger replyTo) {
        boolean connected = OperationalWatchService.isConnected();
        String currentPair = OperationalWatchService.currentPairing();
        UUID currentEpoch = OperationalWatchService.readyEpoch();
        String errorCode = validateOptionalWatchSession(data, connected, currentPair, currentEpoch);
        if (errorCode != null) {
            String status = "WATCH_NOT_CONNECTED".equals(errorCode) ? "UNAVAILABLE" : "REJECTED";
            replySender.send(replyTo, asyncReceipt(requestId, status, false, errorCode));
            return null;
        }
        return new ValidatedWatchSession(currentPair, currentEpoch);
    }

    private void sendReceipt(
            String requestId,
            Messenger replyTo,
            AppleAccountAuthCoordinator.CommandReceipt receipt) {
        if (receipt.accepted()) {
            replySender.send(replyTo, asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            String status = "CLOSED".equals(receipt.errorCode()) || "WATCH_NOT_CONNECTED".equals(receipt.errorCode())
                    ? "UNAVAILABLE" : "REJECTED";
            replySender.send(replyTo, asyncReceipt(requestId, status, false, receipt.errorCode()));
        }
    }

    private static Bundle asyncReceipt(String requestId, String status, boolean accepted, String errorCode) {
        Bundle result = response(requestId, status);
        result.putBoolean("accepted", accepted);
        if (errorCode != null && !errorCode.isEmpty()) {
            result.putString("errorCode", errorCode);
        }
        return result;
    }

    private static Bundle response(String id, String status) {
        Bundle result = new Bundle();
        result.putInt("version", 1);
        result.putString("requestId", id);
        result.putString("status", status);
        return result;
    }

    private static WatchAccountsInfoCodec.Snapshot queryLiveWatchAccounts() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        if (!dispatcher.isConnected()) {
            return null;
        }
        String pair = OperationalWatchService.currentPairing();
        UUID epoch = OperationalWatchService.readyEpoch();
        if (pair == null || epoch == null) {
            return null;
        }
        try {
            return dispatcher.watchAccounts(UUID.fromString(pair), epoch);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static WatchAccountSyncCodec.SyncSnapshot queryLiveWatchAccountSync() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        if (!dispatcher.isConnected()) {
            return null;
        }
        String pair = OperationalWatchService.currentPairing();
        UUID epoch = OperationalWatchService.readyEpoch();
        if (pair == null || epoch == null) {
            return null;
        }
        try {
            return dispatcher.watchAccountSync(UUID.fromString(pair), epoch);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
