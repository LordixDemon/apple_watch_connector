package dev.applewatchandroid.bridge;

import android.content.Context;
import android.os.Bundle;
import android.os.Messenger;
import android.util.Log;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.ToLongFunction;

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
    private static final String LOG_TAG = "AppleAccountAuth";
    private final AppleAccountVaultStore vaultStore;
    private final AppleAccountAuthCoordinator coordinator;
    private final ExecutorService syncExecutor;
    private final BooleanSupplier destroyed;
    private final CompanionIpcSupport.ReplySender replySender;

    AppleAccountCompanionIpcHandler(
            Context context,
            BooleanSupplier destroyed,
            CompanionIpcSupport.ReplySender replySender,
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
        Context appCtx = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        this.coordinator = new AppleAccountAuthCoordinator(
                backend,
                watchProvider,
                snapshot -> {
                    if (!destroyed.getAsBoolean() && statePublisher != null) {
                        statePublisher.run();
                    }
                },
                line -> {
                    if (line == null || line.isEmpty()) {
                        return;
                    }
                    try {
                        Log.w(LOG_TAG, line);
                    } catch (RuntimeException ignored) {
                        // Best-effort logcat output; never block journal append or auth transitions.
                    }
                    try {
                        BridgeJournal.append(appCtx, BridgeJournal.entry("[" + LOG_TAG + "] " + line));
                    } catch (IOException | RuntimeException ignored) {
                        // Best-effort diagnostics; never fail auth transitions on journal I/O.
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
                sendLiveSnapshotReply(
                        requestId,
                        replyTo,
                        CompanionIpcSupport.queryLiveDomain(BridgeIpcDispatcher::watchAccounts),
                        "watchAccounts",
                        WatchAccountsInfoCodec::encodeUtf8,
                        WatchAccountsInfoCodec.Snapshot::revision,
                        WatchAccountsInfoCodec.Snapshot::observedAtMs);
                yield true;
            }
            case "getWatchAccountSync" -> {
                sendLiveSnapshotReply(
                        requestId,
                        replyTo,
                        CompanionIpcSupport.queryLiveDomain(BridgeIpcDispatcher::watchAccountSync),
                        "watchAccountSync",
                        WatchAccountSyncCodec::encodeUtf8,
                        WatchAccountSyncCodec.SyncSnapshot::revision,
                        WatchAccountSyncCodec.SyncSnapshot::observedAtMs);
                yield true;
            }
            case "refreshWatchAccounts" -> {
                handleWatchRefresh(data, requestId, replyTo, OperationalWatchService::requestWatchAccountsRefresh);
                yield true;
            }
            case "refreshWatchAnisette" -> {
                handleWatchRefresh(data, requestId, replyTo, OperationalWatchService::requestWatchAnisetteRefresh);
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
            Bundle result = CompanionIpcSupport.response(requestId, "OK");
            result.putByteArray("appleAccountUtf8", utf8);
            result.putLong("appleAccountRevision", snap.revision());
            result.putLong("appleAccountUpdatedAt", snap.updatedAtMs());
            replySender.send(replyTo, result);
        } finally {
            BridgeCodecSupport.wipe(utf8);
        }
    }

    private <T> void sendLiveSnapshotReply(
            String requestId,
            Messenger replyTo,
            T live,
            String prefix,
            Function<T, byte[]> encoder,
            ToLongFunction<T> revisionGetter,
            ToLongFunction<T> observedAtGetter) {
        byte[] utf8 = null;
        try {
            Bundle result = CompanionIpcSupport.response(requestId, "OK");
            if (live != null) {
                utf8 = encoder.apply(live);
                result.putBoolean(prefix + "Live", true);
                result.putByteArray(prefix + "Utf8", utf8);
                result.putLong(prefix + "Revision", revisionGetter.applyAsLong(live));
                result.putLong(prefix + "ObservedAt", observedAtGetter.applyAsLong(live));
            } else {
                result.putBoolean(prefix + "Live", false);
            }
            replySender.send(replyTo, result);
        } finally {
            BridgeCodecSupport.wipe(utf8);
        }
    }

    private void handleWatchRefresh(
            Bundle data,
            String requestId,
            Messenger replyTo,
            Function<UUID, UUID> refresher) {
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        UUID reqId = refresher.apply(session.epoch());
        if (reqId != null) {
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, "UNAVAILABLE", false, "WATCH_NOT_CONNECTED"));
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
            BridgeCodecSupport.wipe(appleIdUtf8);
            BridgeCodecSupport.wipe(passwordUtf8);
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
            BridgeCodecSupport.wipe(codeUtf8);
            data.remove("twoFactorCodeUtf8");
        }
    }

    private void handleRequestSmsCode(Bundle data, String requestId, Messenger replyTo) {
        if (!data.containsKey("phoneId")) {
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_PHONE_ID"));
            return;
        }
        int phoneId = data.getInt("phoneId", -1);
        sendReceipt(requestId, replyTo, coordinator.requestSmsCode(phoneId));
    }

    private void handleSubmitSmsCode(Bundle data, String requestId, Messenger replyTo) {
        byte[] codeUtf8 = data.getByteArray("twoFactorCodeUtf8");
        try {
            if (!data.containsKey("phoneId")) {
                replySender.send(replyTo,
                        CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_PHONE_ID"));
                return;
            }
            int phoneId = data.getInt("phoneId", -1);
            sendReceipt(requestId, replyTo, coordinator.submitSmsCode(phoneId, codeUtf8));
        } finally {
            BridgeCodecSupport.wipe(codeUtf8);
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
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
            return;
        }
        AppleAccountAuthCoordinator.CommandReceipt receipt =
                AppleAccountSignOutSupport.signOutWithPreClearVault(
                        coordinator,
                        vaultStore::load,
                        syncExecutor,
                        () -> !destroyed.getAsBoolean() && !syncExecutor.isShutdown(),
                        this::runSequencedRemoveFromWatch);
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

        List<String> typesToDelete = AppleAccountSignOutSupport.resolveAccountTypesToDelete(
                BridgeIpcDispatcher.getInstance().watchAccounts(pair, epoch));
        for (String accountType : typesToDelete) {
            if (destroyed.getAsBoolean()
                    || !OperationalWatchService.isConnected()
                    || !epoch.equals(OperationalWatchService.readyEpoch())) {
                break;
            }
            sendDeleteAndAwaitCompletion(pair, epoch, vaultCopy, accountType);
        }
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
            if (AppleAccountSignOutSupport.isTerminalSyncUpdate(cur, pair, epoch, preSendRevision)) {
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
            if (AppleAccountSignOutSupport.isTerminalSyncUpdate(immediate, pair, epoch, preSendRevision)) {
                return;
            }
            latch.await(AppleAccountSignOutSupport.SEQUENCED_DELETE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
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
                replySender.send(replyTo,
                        CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_ACCOUNT_TYPE"));
                return;
            }
            ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
            if (session == null) {
                return;
            }
            if (!coordinator.snapshot().signedIn()) {
                replySender.send(replyTo,
                        CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "NOT_SIGNED_IN"));
                return;
            }
            if (rawPassword != null && rawPassword.length > 0) {
                if (rawPassword.length > WatchAccountSyncCodec.MAX_FIELD_BYTES
                        || !WatchAccountsInfoCodec.isValidUtf8(rawPassword, 0, rawPassword.length)) {
                    replySender.send(replyTo,
                            CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_ARGUMENT"));
                    return;
                }
                rawPasswordCopy = rawPassword.clone();
            }
            final byte[] taskRawPassword = rawPasswordCopy;
            final UUID syncReqId = UUID.fromString(requestId);
            handedOff = tryEnqueueSessionScopedSync(session, taskRawPassword, () ->
                    OperationalWatchService.pushSignedInAccountToWatch(
                            accountType, taskRawPassword, null, skipInventoryCheck, syncReqId));
            sendEnqueueReply(requestId, replyTo, handedOff);
        } finally {
            BridgeCodecSupport.wipe(rawPassword);
            data.remove("rawPasswordUtf8");
            if (!handedOff) {
                BridgeCodecSupport.wipe(rawPasswordCopy);
            }
        }
    }

    private void handleDeleteWatchAppleAccount(Bundle data, String requestId, Messenger replyTo) {
        String accountType = data.getString("accountType");
        if (!isSupportedWatchSyncAccountType(accountType)) {
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_ACCOUNT_TYPE"));
            return;
        }
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        if (!coordinator.snapshot().signedIn()) {
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "NOT_SIGNED_IN"));
            return;
        }
        final UUID delReqId = UUID.fromString(requestId);
        boolean queued = tryEnqueueSessionScopedSync(session, null, () ->
                OperationalWatchService.deleteSignedInAccountFromWatch(accountType, null, delReqId));
        sendEnqueueReply(requestId, replyTo, queued);
    }

    private void handleRespondWatchAccountPrompt(Bundle data, String requestId, Messenger replyTo) {
        byte[] cred = data.getByteArray("credentialUtf8");
        byte[] credCopy = null;
        boolean handedOff = false;
        try {
            String rawPromptIdn = data.getString("promptIdn");
            if (rawPromptIdn == null || !BridgeCodecSupport.isCanonicalUuid(rawPromptIdn)) {
                replySender.send(replyTo,
                        CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_PROMPT_ID"));
                return;
            }
            if (cred == null || cred.length == 0
                    || cred.length > WatchAccountSyncCodec.MAX_FIELD_BYTES
                    || !WatchAccountsInfoCodec.isValidUtf8(cred, 0, cred.length)) {
                replySender.send(replyTo,
                        CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_CREDENTIAL"));
                return;
            }
            ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
            if (session == null) {
                return;
            }
            credCopy = cred.clone();
            final UUID promptUuid = UUID.fromString(rawPromptIdn);
            final UUID reqUuid = UUID.fromString(requestId);
            final byte[] taskCred = credCopy;
            handedOff = tryEnqueueSessionScopedSync(session, taskCred, () ->
                    OperationalWatchService.respondWatchAccountPrompt(promptUuid, taskCred, reqUuid));
            sendEnqueueReply(requestId, replyTo, handedOff);
        } finally {
            BridgeCodecSupport.wipe(cred);
            data.remove("credentialUtf8");
            if (!handedOff) {
                BridgeCodecSupport.wipe(credCopy);
            }
        }
    }

    private void handleCancelWatchAccountPrompt(Bundle data, String requestId, Messenger replyTo) {
        String rawPromptIdn = data.getString("promptIdn");
        if (rawPromptIdn == null || !BridgeCodecSupport.isCanonicalUuid(rawPromptIdn)) {
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, "REJECTED", false, "INVALID_PROMPT_ID"));
            return;
        }
        ValidatedWatchSession session = requireLiveWatchSession(data, requestId, replyTo);
        if (session == null) {
            return;
        }
        final UUID promptUuid = UUID.fromString(rawPromptIdn);
        final UUID reqUuid = UUID.fromString(requestId);
        boolean queued = tryEnqueueSessionScopedSync(session, null, () ->
                OperationalWatchService.cancelWatchAccountPrompt(promptUuid, reqUuid));
        sendEnqueueReply(requestId, replyTo, queued);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private record ValidatedWatchSession(String pair, UUID epoch) { }

    static boolean isSupportedWatchSyncAccountType(String accountType) {
        return WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(accountType)
                || WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT.equals(accountType);
    }

    static String validateOptionalWatchSession(
            Bundle data,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        return CompanionIpcSupport.validateOptionalWatchSession(
                data, connected, currentPair, currentEpoch);
    }

    static String validateOptionalWatchSessionStrings(
            String reqPair,
            String reqEpoch,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        return CompanionIpcSupport.validateOptionalWatchSessionStrings(
                reqPair, reqEpoch, connected, currentPair, currentEpoch);
    }

    private boolean tryEnqueueSessionScopedSync(
            ValidatedWatchSession session,
            byte[] ownedSecret,
            Runnable action) {
        if (destroyed.getAsBoolean() || syncExecutor.isShutdown()) {
            return false;
        }
        try {
            syncExecutor.execute(() -> {
                try {
                    if (!session.pair().equals(OperationalWatchService.currentPairing())
                            || !session.epoch().equals(OperationalWatchService.readyEpoch())) {
                        return;
                    }
                    action.run();
                } finally {
                    BridgeCodecSupport.wipe(ownedSecret);
                }
            });
            return true;
        } catch (RejectedExecutionException shutdown) {
            return false;
        }
    }

    private void sendEnqueueReply(String requestId, Messenger replyTo, boolean queued) {
        if (queued) {
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(requestId, "UNAVAILABLE", false, "CLOSED"));
        }
    }

    private ValidatedWatchSession requireLiveWatchSession(
            Bundle data, String requestId, Messenger replyTo) {
        boolean connected = OperationalWatchService.isConnected();
        String currentPair = OperationalWatchService.currentPairing();
        UUID currentEpoch = OperationalWatchService.readyEpoch();
        String errorCode = CompanionIpcSupport.validateOptionalWatchSession(
                data, connected, currentPair, currentEpoch);
        if (errorCode != null) {
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(
                    requestId, CompanionIpcSupport.statusForSessionError(errorCode), false, errorCode));
            return null;
        }
        return new ValidatedWatchSession(currentPair, currentEpoch);
    }

    private void sendReceipt(
            String requestId,
            Messenger replyTo,
            AppleAccountAuthCoordinator.CommandReceipt receipt) {
        if (receipt.accepted()) {
            replySender.send(replyTo, CompanionIpcSupport.asyncReceipt(requestId, "QUEUED", true, null));
        } else {
            String status = "CLOSED".equals(receipt.errorCode()) || "WATCH_NOT_CONNECTED".equals(receipt.errorCode())
                    ? "UNAVAILABLE" : "REJECTED";
            replySender.send(replyTo,
                    CompanionIpcSupport.asyncReceipt(requestId, status, false, receipt.errorCode()));
        }
    }
}
