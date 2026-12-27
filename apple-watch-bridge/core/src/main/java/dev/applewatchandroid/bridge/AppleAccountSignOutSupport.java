package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Shared sign-out + sequenced Watch account-removal helpers consumed by both Android
 * ({@code AppleAccountCompanionIpcHandler}) and Desktop ({@code DesktopAppleAccountAuthController}).
 *
 * <p>Guarantees that any pre-clear vault snapshot is unconditionally closed on rejected sign-out,
 * unchecked exception, scheduler shutdown, or completion of the sequenced Watch delete callback,
 * without ever racing with an accepted async {@code runSignOut} worker. Strictly Android API 33
 * compatible.</p>
 */
final class AppleAccountSignOutSupport {
    static final long SEQUENCED_DELETE_TIMEOUT_MS = 15_000L;

    @FunctionalInterface
    interface VaultLoader {
        AppleAccountVaultCodec.VaultRecord load() throws Exception;
    }

    private AppleAccountSignOutSupport() {
    }

    static List<String> resolveAccountTypesToDelete(WatchAccountsInfoCodec.Snapshot accounts) {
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

    static boolean isTerminalSyncUpdate(
            WatchAccountSyncCodec.SyncSnapshot snapshot,
            UUID expectedPair,
            UUID expectedEpoch,
            long preSendRevision) {
        if (snapshot == null) {
            return false;
        }
        if (expectedPair != null && !expectedPair.equals(snapshot.pair())) {
            return false;
        }
        if (expectedEpoch != null && !expectedEpoch.equals(snapshot.epoch())) {
            return false;
        }
        return snapshot.revision() > preSendRevision
                && snapshot.state() != WatchAccountSyncCodec.SyncState.SYNCING;
    }

    static AppleAccountAuthCoordinator.CommandReceipt signOutWithPreClearVault(
            AppleAccountAuthCoordinator coordinator,
            VaultLoader preClearLoader,
            Executor syncExecutor,
            BooleanSupplier canSchedule,
            Consumer<AppleAccountVaultCodec.VaultRecord> onOwnedVault) {
        Objects.requireNonNull(coordinator, "Missing AppleAccountAuthCoordinator");
        Objects.requireNonNull(preClearLoader, "Missing VaultLoader");
        Objects.requireNonNull(syncExecutor, "Missing syncExecutor");
        Objects.requireNonNull(canSchedule, "Missing canSchedule");
        Objects.requireNonNull(onOwnedVault, "Missing onOwnedVault");

        final AtomicReference<AppleAccountVaultCodec.VaultRecord> capturedVault =
                new AtomicReference<>();
        AppleAccountAuthCoordinator.CommandReceipt receipt = null;
        try {
            receipt = coordinator.signOut(
                    () -> {
                        try {
                            AppleAccountVaultCodec.VaultRecord loaded = preClearLoader.load();
                            AppleAccountVaultCodec.VaultRecord prev = capturedVault.getAndSet(loaded);
                            if (prev != null && prev != loaded) {
                                prev.close();
                            }
                        } catch (Exception ignored) {
                            AppleAccountVaultCodec.VaultRecord prev = capturedVault.getAndSet(null);
                            if (prev != null) {
                                prev.close();
                            }
                        }
                    },
                    () -> {
                        AppleAccountVaultCodec.VaultRecord vaultCopy = capturedVault.getAndSet(null);
                        if (vaultCopy == null) {
                            return;
                        }
                        boolean handedOff = false;
                        try {
                            if (canSchedule.getAsBoolean()) {
                                syncExecutor.execute(() -> {
                                    try (AppleAccountVaultCodec.VaultRecord owned = vaultCopy) {
                                        onOwnedVault.accept(owned);
                                    }
                                });
                                handedOff = true;
                            }
                        } catch (RejectedExecutionException ignored) {
                            // Closing; vaultCopy closed in finally.
                        } finally {
                            if (!handedOff) {
                                vaultCopy.close();
                            }
                        }
                    });
            return receipt;
        } finally {
            if (receipt == null || !receipt.accepted()) {
                AppleAccountVaultCodec.VaultRecord leaked = capturedVault.getAndSet(null);
                if (leaked != null) {
                    leaked.close();
                }
            }
        }
    }
}
