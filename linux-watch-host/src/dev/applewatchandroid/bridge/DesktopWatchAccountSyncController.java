package dev.applewatchandroid.bridge;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;

/**
 * Shared desktop (Linux and Windows) in-JVM controller for Phase A3 Watch Apple Account sync.
 *
 * <p>Loads sealed credentials directly from {@link DesktopAppleAccountVault} inside the JVM,
 * builds a minimal {@link WatchAccountSyncIpcCodec.Request}, and enqueues it onto the bounded
 * {@link ProtocolHost.OutboundAppMessage} queue via {@link ProtocolHost#offerOutbound} — so
 * zero credentials or PII ever cross stdin, stdout, or {@code protocol.log}.</p>
 */
final class DesktopWatchAccountSyncController {
    private final DesktopAppleAccountVault vault;
    private final BlockingQueue<ProtocolHost.OutboundAppMessage> outbound;

    DesktopWatchAccountSyncController(
            DesktopSecretStore secrets,
            BlockingQueue<ProtocolHost.OutboundAppMessage> outbound) {
        if (secrets == null || outbound == null) {
            throw new IllegalArgumentException("DesktopSecretStore and outbound queue are required");
        }
        this.vault = new DesktopAppleAccountVault(secrets);
        this.outbound = outbound;
    }

    boolean enqueuePushITunesStore(
            UUID pair,
            UUID epoch,
            UUID requestId,
            byte[] optionalRawPasswordUtf8,
            byte[] optionalStorefrontUtf8,
            boolean skipInventoryCheck) throws Exception {
        try (AppleAccountVaultCodec.VaultRecord record = vault.load()) {
            if (record == null) {
                return false;
            }
            long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
            WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForITunesStore(
                    pair, epoch, requestId, deadlineMs, record,
                    optionalRawPasswordUtf8, optionalStorefrontUtf8, skipInventoryCheck);
            return enqueueRequest(req);
        }
    }

    boolean enqueuePushAppleAccount(
            UUID pair,
            UUID epoch,
            UUID requestId,
            byte[] optionalRawPasswordUtf8,
            boolean skipInventoryCheck) throws Exception {
        try (AppleAccountVaultCodec.VaultRecord record = vault.load()) {
            if (record == null) {
                return false;
            }
            long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
            WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForAppleAccount(
                    pair, epoch, requestId, deadlineMs, record,
                    optionalRawPasswordUtf8, skipInventoryCheck);
            return enqueueRequest(req);
        }
    }

    boolean enqueueDeleteAccount(
            UUID pair,
            UUID epoch,
            UUID requestId,
            String accountType,
            byte[] optionalTargetIdentifierUtf8) throws Exception {
        try (AppleAccountVaultCodec.VaultRecord record = vault.load()) {
            if (record == null) {
                return false;
            }
            long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
            return enqueueDeleteAccount(
                    pair, epoch, requestId, deadlineMs, record, accountType, optionalTargetIdentifierUtf8);
        }
    }

    boolean enqueueDeleteAccount(
            UUID pair,
            UUID epoch,
            UUID requestId,
            long deadlineMs,
            AppleAccountVaultCodec.VaultRecord vault,
            String accountType,
            byte[] optionalTargetIdentifierUtf8) {
        if (vault == null || vault.isDestroyed()) {
            return false;
        }
        WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.fromVaultForDelete(
                pair, epoch, requestId, deadlineMs, vault, accountType, optionalTargetIdentifierUtf8);
        return enqueueRequest(req);
    }

    boolean enqueuePromptResponse(
            UUID pair,
            UUID epoch,
            UUID requestId,
            UUID promptIdn,
            byte[] credentialUtf8) {
        long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
        WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.forPromptResponse(
                pair, epoch, requestId, deadlineMs, promptIdn, credentialUtf8);
        return enqueueRequest(req);
    }

    boolean enqueuePromptCancel(
            UUID pair,
            UUID epoch,
            UUID requestId,
            UUID promptIdn) {
        long deadlineMs = BridgeClock.elapsedRealtime() + WatchAccountSyncSession.SYNC_TIMEOUT_MS;
        WatchAccountSyncIpcCodec.Request req = WatchAccountSyncIpcCodec.forPromptCancel(
                pair, epoch, requestId, deadlineMs, promptIdn);
        return enqueueRequest(req);
    }

    private boolean enqueueRequest(WatchAccountSyncIpcCodec.Request req) {
        boolean handedOff = false;
        try {
            ProtocolHost.OutboundAppMessage outgoing = new ProtocolHost.OutboundAppMessage(
                    IdsApplicationRoute.ACCOUNTS_SYNC_SERVICE,
                    0,
                    null,
                    true,
                    null,
                    null,
                    req);
            handedOff = true;
            return ProtocolHost.offerOutbound(outbound, outgoing);
        } finally {
            if (!handedOff) {
                req.close();
            }
        }
    }
}
