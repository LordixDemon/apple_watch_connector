package dev.applewatchandroid.bridge;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * In-memory, synchronized Phase A1 Watch accounts, {@code AKDevice}, and ephemeral
 * hardware Anisette session bound to one {@code (pairId, epoch)} operational transport.
 *
 * <p>All secret/PII buffers remain exclusively in JVM memory as wipeable {@code byte[]}
 * structures and are cleared unconditionally on replacement, Anisette TTL expiration
 * ({@value #ANISETTE_TTL_MS} ms), disconnect, and {@link #destroy()}. Strictly Android API 33 compatible.</p>
 */
final class WatchAccountSession implements AutoCloseable {
    static final long RPC_TIMEOUT_MS = 30_000L;
    static final long ANISETTE_TTL_MS = 60_000L;
    static final long ANISETTE_IDS_EXPIRY_SECONDS = 300L;
    static final int MAX_COALESCED_WAITERS = 16;

    sealed interface PrepareOutcome {
        record SendNew() implements PrepareOutcome { }
        record Coalesced(String messageUuid) implements PrepareOutcome {
            public Coalesced {
                if (messageUuid == null || messageUuid.isEmpty()) {
                    throw new IllegalArgumentException("Missing coalesced message UUID");
                }
            }
        }
    }

    record AccountsOutcome(boolean matched, List<UUID> completedRequestIds) {
        AccountsOutcome {
            completedRequestIds = completedRequestIds == null ? List.of() : List.copyOf(completedRequestIds);
        }
    }

    record AnisetteOutcome(boolean matched, List<UUID> completedRequestIds, boolean success) {
        AnisetteOutcome {
            completedRequestIds = completedRequestIds == null ? List.of() : List.copyOf(completedRequestIds);
        }
    }

    record PollOutcome(
            boolean snapshotChanged,
            List<UUID> timedOutAccountsRequestIds,
            List<UUID> timedOutAnisetteRequestIds) {
        PollOutcome {
            timedOutAccountsRequestIds = timedOutAccountsRequestIds == null
                    ? List.of() : List.copyOf(timedOutAccountsRequestIds);
            timedOutAnisetteRequestIds = timedOutAnisetteRequestIds == null
                    ? List.of() : List.copyOf(timedOutAnisetteRequestIds);
        }
    }

    private final UUID pairId;
    private final UUID epoch;
    private long revision;
    private long observedAtMs;
    private final List<WatchAccountsInfoCodec.AccountRecord> accounts = new ArrayList<>();
    private boolean accountsObserved;
    private WatchAccountsInfoCodec.WatchAkDevice watchDevice;
    private long watchDeviceObservedAtMs;
    private WatchAnisetteCodec.AnisetteData anisetteData;
    private long anisetteFetchedElapsedMs;
    private long anisetteObservedAtWallMs;
    private long anisetteExpiresAtWallMs;
    private String lastErrorCode;

    private String pendingAccountsMessageUuid;
    private final List<UUID> accountsWaiterRequestIds = new ArrayList<>();
    private long pendingAccountsSentAtMs;

    private UUID pendingAnisetteAkid;
    private String pendingAnisetteMessageUuid;
    private final List<UUID> anisetteWaiterRequestIds = new ArrayList<>();
    private long pendingAnisetteSentAtMs;

    private boolean destroyed;

    WatchAccountSession(UUID pairId, UUID epoch) {
        this.pairId = Objects.requireNonNull(pairId, "Missing pairId");
        this.epoch = Objects.requireNonNull(epoch, "Missing epoch");
    }

    synchronized UUID pairId() {
        return pairId;
    }

    synchronized UUID epoch() {
        return epoch;
    }

    synchronized boolean isDestroyed() {
        return destroyed;
    }

    synchronized PrepareOutcome prepareAccountsRefresh(UUID requestId, long nowElapsedMs) {
        requireAlive();
        if (requestId == null) {
            throw new IllegalArgumentException("Missing Watch accounts requestId");
        }
        if (pendingAccountsMessageUuid != null && !isTimedOut(pendingAccountsSentAtMs, nowElapsedMs)) {
            if (!accountsWaiterRequestIds.contains(requestId)) {
                if (accountsWaiterRequestIds.size() >= MAX_COALESCED_WAITERS) {
                    throw new IllegalStateException("Watch accounts waiter limit reached");
                }
                accountsWaiterRequestIds.add(requestId);
            }
            return new PrepareOutcome.Coalesced(pendingAccountsMessageUuid);
        }
        return new PrepareOutcome.SendNew();
    }

    synchronized void markAccountsRequestSent(UUID requestId, String idsMessageUuid, long nowElapsedMs) {
        requireAlive();
        if (requestId == null || idsMessageUuid == null || idsMessageUuid.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid Watch accounts sent metadata");
        }
        pendingAccountsMessageUuid = idsMessageUuid.trim().toUpperCase(Locale.ROOT);
        accountsWaiterRequestIds.clear();
        accountsWaiterRequestIds.add(requestId);
        pendingAccountsSentAtMs = nowElapsedMs;
    }

    synchronized PrepareOutcome prepareAnisetteFetch(UUID requestId, long nowElapsedMs) {
        requireAlive();
        if (requestId == null) {
            throw new IllegalArgumentException("Missing Watch Anisette requestId");
        }
        if (pendingAnisetteMessageUuid != null
                && pendingAnisetteAkid != null
                && !isTimedOut(pendingAnisetteSentAtMs, nowElapsedMs)) {
            if (!anisetteWaiterRequestIds.contains(requestId)) {
                if (anisetteWaiterRequestIds.size() >= MAX_COALESCED_WAITERS) {
                    throw new IllegalStateException("Watch Anisette waiter limit reached");
                }
                anisetteWaiterRequestIds.add(requestId);
            }
            return new PrepareOutcome.Coalesced(pendingAnisetteMessageUuid);
        }
        return new PrepareOutcome.SendNew();
    }

    synchronized void markAnisetteRequestSent(
            UUID requestId,
            UUID akid,
            String idsMessageUuid,
            long nowElapsedMs) {
        requireAlive();
        if (requestId == null || akid == null || idsMessageUuid == null || idsMessageUuid.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid Watch Anisette sent metadata");
        }
        pendingAnisetteAkid = akid;
        pendingAnisetteMessageUuid = idsMessageUuid.trim().toUpperCase(Locale.ROOT);
        anisetteWaiterRequestIds.clear();
        anisetteWaiterRequestIds.add(requestId);
        pendingAnisetteSentAtMs = nowElapsedMs;
    }

    synchronized AccountsOutcome recordAccountsInfoResponse(
            String peerResponseIdentifier,
            WatchAccountsInfoCodec.ParsedAccountsInfoResponse parsed,
            long nowWallMs) {
        if (destroyed
                || parsed == null
                || pendingAccountsMessageUuid == null
                || peerResponseIdentifier == null
                || !pendingAccountsMessageUuid.equalsIgnoreCase(peerResponseIdentifier.trim())) {
            return new AccountsOutcome(false, List.of());
        }
        List<WatchAccountsInfoCodec.AccountRecord> copiedAccounts = new ArrayList<>(parsed.accounts().size());
        WatchAccountsInfoCodec.WatchAkDevice copiedDevice = null;
        try {
            for (WatchAccountsInfoCodec.AccountRecord record : parsed.accounts()) {
                copiedAccounts.add(record.copy());
            }
            if (parsed.watchDevice() != null) {
                copiedDevice = parsed.watchDevice().copy();
            }
        } catch (RuntimeException failure) {
            for (WatchAccountsInfoCodec.AccountRecord record : copiedAccounts) {
                record.destroy();
            }
            if (copiedDevice != null) {
                copiedDevice.destroy();
            }
            throw failure;
        }

        wipeStoredAccounts();
        accounts.addAll(copiedAccounts);
        accountsObserved = true;
        if (watchDevice != null) {
            watchDevice.destroy();
        }
        watchDevice = copiedDevice;

        long clampedWall = BridgeCodecSupport.clampEpochMs(nowWallMs);
        advanceObservedAt(clampedWall);
        if (watchDevice != null) {
            watchDeviceObservedAtMs = Math.max(watchDeviceObservedAtMs, clampedWall);
        } else {
            watchDeviceObservedAtMs = 0L;
        }
        lastErrorCode = null;
        revision++;

        List<UUID> completed = List.copyOf(accountsWaiterRequestIds);
        pendingAccountsMessageUuid = null;
        accountsWaiterRequestIds.clear();
        pendingAccountsSentAtMs = 0L;
        return new AccountsOutcome(true, completed);
    }

    synchronized AccountsOutcome recordAccountsInfoMalformed(
            String peerResponseIdentifier,
            long nowWallMs) {
        if (destroyed
                || pendingAccountsMessageUuid == null
                || peerResponseIdentifier == null
                || !pendingAccountsMessageUuid.equalsIgnoreCase(peerResponseIdentifier.trim())) {
            return new AccountsOutcome(false, List.of());
        }
        List<UUID> completed = List.copyOf(accountsWaiterRequestIds);
        pendingAccountsMessageUuid = null;
        accountsWaiterRequestIds.clear();
        pendingAccountsSentAtMs = 0L;

        lastErrorCode = "ACCOUNTS_INFO_MALFORMED";
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return new AccountsOutcome(true, completed);
    }

    synchronized AnisetteOutcome recordAnisetteReply(
            WatchAnisetteCodec.Reply reply,
            long nowElapsedMs,
            long nowWallMs) {
        if (destroyed
                || reply == null
                || pendingAnisetteAkid == null
                || !pendingAnisetteAkid.equals(reply.akrid())) {
            return new AnisetteOutcome(false, List.of(), false);
        }
        List<UUID> completed = List.copyOf(anisetteWaiterRequestIds);
        pendingAnisetteAkid = null;
        pendingAnisetteMessageUuid = null;
        anisetteWaiterRequestIds.clear();
        pendingAnisetteSentAtMs = 0L;

        long clampedWall = BridgeCodecSupport.clampEpochMs(nowWallMs);
        if (reply.success() && reply.anisetteData() != null) {
            WatchAnisetteCodec.AnisetteData copy = reply.anisetteData().copy();
            if (anisetteData != null) {
                anisetteData.destroy();
            }
            anisetteData = copy;
            anisetteFetchedElapsedMs = nowElapsedMs;
            anisetteObservedAtWallMs = clampedWall;
            anisetteExpiresAtWallMs = BridgeCodecSupport.clampEpochMs(clampedWall + ANISETTE_TTL_MS);
            lastErrorCode = null;
            advanceObservedAt(clampedWall);
            revision++;
            return new AnisetteOutcome(true, completed, true);
        }

        lastErrorCode = "ANISETTE_FAILED";
        advanceObservedAt(clampedWall);
        revision++;
        return new AnisetteOutcome(true, completed, false);
    }

    synchronized AnisetteOutcome recordAnisetteMalformed(
            String peerResponseIdentifier,
            long nowWallMs) {
        if (destroyed
                || pendingAnisetteMessageUuid == null
                || peerResponseIdentifier == null
                || !pendingAnisetteMessageUuid.equalsIgnoreCase(peerResponseIdentifier.trim())) {
            return new AnisetteOutcome(false, List.of(), false);
        }
        List<UUID> completed = List.copyOf(anisetteWaiterRequestIds);
        pendingAnisetteAkid = null;
        pendingAnisetteMessageUuid = null;
        anisetteWaiterRequestIds.clear();
        pendingAnisetteSentAtMs = 0L;

        lastErrorCode = "ANISETTE_MALFORMED";
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return new AnisetteOutcome(true, completed, false);
    }

    synchronized PollOutcome poll(long nowElapsedMs, long nowWallMs) {
        if (destroyed) {
            return new PollOutcome(false, List.of(), List.of());
        }
        boolean changed = false;
        List<UUID> timedOutAccounts = List.of();
        List<UUID> timedOutAnisette = List.of();

        if (anisetteData != null && isAnisetteExpired(nowElapsedMs)) {
            anisetteData.destroy();
            anisetteData = null;
            anisetteFetchedElapsedMs = 0L;
            anisetteObservedAtWallMs = 0L;
            anisetteExpiresAtWallMs = 0L;
            changed = true;
        }
        if (pendingAccountsMessageUuid != null && isTimedOut(pendingAccountsSentAtMs, nowElapsedMs)) {
            timedOutAccounts = List.copyOf(accountsWaiterRequestIds);
            pendingAccountsMessageUuid = null;
            accountsWaiterRequestIds.clear();
            pendingAccountsSentAtMs = 0L;
            lastErrorCode = "ACCOUNTS_INFO_TIMEOUT";
            changed = true;
        }
        if (pendingAnisetteAkid != null && isTimedOut(pendingAnisetteSentAtMs, nowElapsedMs)) {
            timedOutAnisette = List.copyOf(anisetteWaiterRequestIds);
            pendingAnisetteAkid = null;
            pendingAnisetteMessageUuid = null;
            anisetteWaiterRequestIds.clear();
            pendingAnisetteSentAtMs = 0L;
            lastErrorCode = "ANISETTE_TIMEOUT";
            changed = true;
        }
        if (changed) {
            advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
            revision++;
        }
        return new PollOutcome(changed, timedOutAccounts, timedOutAnisette);
    }

    synchronized boolean hasObservedAccounts() {
        return !destroyed && accountsObserved;
    }

    synchronized List<WatchAccountsInfoCodec.AccountRecord> copyAccountsByType(String accountType) {
        if (destroyed || accountType == null || accountType.isEmpty()) {
            return List.of();
        }
        List<WatchAccountsInfoCodec.AccountRecord> matched = new ArrayList<>();
        try {
            for (WatchAccountsInfoCodec.AccountRecord record : accounts) {
                if (accountType.equals(record.type())) {
                    matched.add(record.copy());
                }
            }
            return matched;
        } catch (RuntimeException failure) {
            for (WatchAccountsInfoCodec.AccountRecord record : matched) {
                record.destroy();
            }
            throw failure;
        }
    }

    synchronized boolean hasIdentifier(byte[] identifierUtf8) {
        if (destroyed || identifierUtf8 == null || identifierUtf8.length == 0) {
            return false;
        }
        byte[] targetUpper = asciiUpperCopy(identifierUtf8);
        try {
            for (WatchAccountsInfoCodec.AccountRecord record : accounts) {
                byte[] existingId = record.identifierUtf8();
                if (existingId == null) {
                    continue;
                }
                byte[] existingUpper = null;
                try {
                    existingUpper = asciiUpperCopy(existingId);
                    if (MessageDigest.isEqual(targetUpper, existingUpper)) {
                        return true;
                    }
                } finally {
                    Arrays.fill(existingId, (byte) 0);
                    if (existingUpper != null) {
                        Arrays.fill(existingUpper, (byte) 0);
                    }
                }
            }
            return false;
        } finally {
            Arrays.fill(targetUpper, (byte) 0);
        }
    }

    private static byte[] asciiUpperCopy(byte[] src) {
        byte[] out = new byte[src.length];
        for (int i = 0; i < src.length; i++) {
            int b = src[i] & 0xff;
            if (b >= 'a' && b <= 'z') {
                out[i] = (byte) (b - ('a' - 'A'));
            } else {
                out[i] = (byte) b;
            }
        }
        return out;
    }

    synchronized WatchAccountsInfoCodec.WatchAkDevice copyWatchAkDevice() {
        if (destroyed || watchDevice == null || watchDevice.isDestroyed()) {
            return null;
        }
        return watchDevice.copy();
    }

    synchronized WatchAnisetteCodec.AnisetteData copyFreshAnisette(long nowElapsedMs) {
        if (destroyed || anisetteData == null || anisetteData.isDestroyed() || isAnisetteExpired(nowElapsedMs)) {
            return null;
        }
        return anisetteData.copy();
    }

    synchronized WatchAccountsInfoCodec.Snapshot snapshot() {
        List<WatchAccountsInfoCodec.AccountSummary> summaries = new ArrayList<>(accounts.size());
        for (WatchAccountsInfoCodec.AccountRecord record : accounts) {
            if (record.isLocalITunesStorePlaceholder()) {
                continue;
            }
            summaries.add(record.toSummary());
        }
        boolean hasDevice = !destroyed && watchDevice != null && !watchDevice.isDestroyed();
        boolean hasAnisette = !destroyed && anisetteData != null && !anisetteData.isDestroyed();
        return new WatchAccountsInfoCodec.Snapshot(
                WatchAccountsInfoCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAtMs,
                summaries,
                hasDevice,
                hasDevice ? watchDeviceObservedAtMs : 0L,
                hasAnisette,
                hasAnisette ? anisetteObservedAtWallMs : 0L,
                hasAnisette ? anisetteExpiresAtWallMs : 0L,
                lastErrorCode);
    }

    synchronized void destroy() {
        destroyed = true;
        accountsObserved = false;
        wipeStoredAccounts();
        if (watchDevice != null) {
            watchDevice.destroy();
            watchDevice = null;
        }
        watchDeviceObservedAtMs = 0L;
        if (anisetteData != null) {
            anisetteData.destroy();
            anisetteData = null;
        }
        anisetteFetchedElapsedMs = 0L;
        anisetteObservedAtWallMs = 0L;
        anisetteExpiresAtWallMs = 0L;
        lastErrorCode = null;
        pendingAccountsMessageUuid = null;
        accountsWaiterRequestIds.clear();
        pendingAccountsSentAtMs = 0L;
        pendingAnisetteAkid = null;
        pendingAnisetteMessageUuid = null;
        anisetteWaiterRequestIds.clear();
        pendingAnisetteSentAtMs = 0L;
    }

    @Override
    public void close() {
        destroy();
    }

    @Override
    public String toString() {
        return "WatchAccountSession[values withheld]";
    }

    private void requireAlive() {
        if (destroyed) {
            throw new IllegalStateException("WatchAccountSession is destroyed");
        }
    }

    private void wipeStoredAccounts() {
        for (WatchAccountsInfoCodec.AccountRecord record : accounts) {
            record.destroy();
        }
        accounts.clear();
    }

    private boolean isAnisetteExpired(long nowElapsedMs) {
        return nowElapsedMs < anisetteFetchedElapsedMs
                || nowElapsedMs - anisetteFetchedElapsedMs >= ANISETTE_TTL_MS;
    }

    private static boolean isTimedOut(long sentElapsedMs, long nowElapsedMs) {
        return nowElapsedMs < sentElapsedMs || nowElapsedMs - sentElapsedMs >= RPC_TIMEOUT_MS;
    }

    private void advanceObservedAt(long clampedWallMs) {
        if (clampedWallMs > observedAtMs) {
            observedAtMs = clampedWallMs;
        }
    }
}
