package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * In-memory, synchronized Phase A3 Watch Apple Account sync state machine bound to one
 * {@code (pairId, epoch)} operational transport.
 *
 * <p>Handles collision resolution against observed {@link WatchAccountSession} inventory
 * using constant-time byte comparisons, single in-flight outbound correlation by
 * {@code ACRemoteDeviceMessage} {@code idn <-> sid}, Watch-initiated {@code prompt} tracking,
 * post-sync {@code NSSAccountsInfo} verification clearing, and timeout polling. Strictly
 * Android API 33 compatible.</p>
 */
final class WatchAccountSyncSession implements AutoCloseable {
    static final long SYNC_TIMEOUT_MS = 60_000L;
    static final long PROMPT_TIMEOUT_MS = 60_000L;
    static final int MAX_UUID_GENERATION_ATTEMPTS = 8;

    static final class PushResolution implements AutoCloseable {
        enum Action {
            INVENTORY_REQUIRED,
            CONFLICT,
            NEW_ACCOUNT,
            AUTH_EXISTING
        }

        private final Action action;
        private final byte[] identifierUtf8;
        private boolean destroyed;

        private PushResolution(Action action, byte[] identifierUtf8) {
            this.action = Objects.requireNonNull(action, "Missing PushResolution action");
            this.identifierUtf8 = identifierUtf8 == null ? null : identifierUtf8.clone();
        }

        static PushResolution inventoryRequired() {
            return new PushResolution(Action.INVENTORY_REQUIRED, null);
        }

        static PushResolution conflict() {
            return new PushResolution(Action.CONFLICT, null);
        }

        static PushResolution newAccount(byte[] identifierUtf8) {
            if (!hasBytes(identifierUtf8)) {
                throw new IllegalArgumentException("Missing fresh account identifier");
            }
            return new PushResolution(Action.NEW_ACCOUNT, identifierUtf8);
        }

        static PushResolution authExisting(byte[] identifierUtf8) {
            if (!hasBytes(identifierUtf8)) {
                throw new IllegalArgumentException("Missing existing account identifier");
            }
            return new PushResolution(Action.AUTH_EXISTING, identifierUtf8);
        }

        Action action() {
            return action;
        }

        byte[] identifierUtf8() {
            return destroyed || identifierUtf8 == null ? null : identifierUtf8.clone();
        }

        boolean isDestroyed() {
            return destroyed;
        }

        void destroy() {
            destroyed = true;
            wipe(identifierUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "PushResolution[action=" + action + ", identifier withheld]";
        }
    }

    record ReplyOutcome(
            boolean matched,
            UUID completedRequestId,
            boolean success,
            boolean shouldRefreshAccounts) {
    }

    record PromptRegistration(UUID supersededPromptIdn) {
    }

    record PollOutcome(
            boolean snapshotChanged,
            UUID timedOutRequestId,
            UUID timedOutPromptIdn) {
    }

    private final UUID pairId;
    private final UUID epoch;
    private long revision;
    private long observedAtMs;
    private WatchAccountSyncCodec.SyncState state = WatchAccountSyncCodec.SyncState.IDLE;

    private String lastOperation;
    private String lastAccountType;
    private String lastCommand;
    private Boolean lastReplySuccess;
    private String lastErrorDomain;
    private Long lastErrorCode;
    private String lastErrorReason;
    private String lastErrorChain;
    private boolean verificationPending;

    private UUID pendingRequestId;
    private UUID pendingIdn;
    private WatchAccountSyncIpcCodec.Operation pendingOperation;
    private String pendingAccountType;
    private String pendingCommand;
    private long pendingSentElapsedMs;

    private UUID pendingPromptIdn;
    private String pendingPromptAccountType;
    private boolean pendingPromptNeedsReply;
    private long pendingPromptReceivedElapsedMs;
    private long pendingPromptObservedAtMs;

    private boolean destroyed;

    WatchAccountSyncSession(UUID pairId, UUID epoch) {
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

    synchronized boolean hasPendingPrompt() {
        return !destroyed && pendingPromptIdn != null;
    }

    synchronized UUID pendingPromptIdn() {
        return destroyed ? null : pendingPromptIdn;
    }

    synchronized PushResolution resolvePushAction(
            WatchAccountSession acctSession,
            WatchAccountSyncIpcCodec.Request req) {
        requireAlive();
        if (acctSession == null || req == null || req.isDestroyed()) {
            throw new IllegalArgumentException("Missing Watch account sync collision resolution inputs");
        }
        if (!req.skipInventoryCheck() && !acctSession.hasObservedAccounts()) {
            return PushResolution.inventoryRequired();
        }
        List<WatchAccountsInfoCodec.AccountRecord> existing =
                acctSession.copyAccountsByType(req.accountType());
        byte[] matchedIdentifier = null;
        boolean hasRealExisting = false;
        try {
            for (WatchAccountsInfoCodec.AccountRecord record : existing) {
                if (record.isLocalITunesStorePlaceholder()) {
                    continue;
                }
                hasRealExisting = true;
                if (!matchesIdentity(record, req)) {
                    return PushResolution.conflict();
                }
                if (matchedIdentifier == null) {
                    byte[] candidateId = record.identifierUtf8();
                    if (hasBytes(candidateId)) {
                        matchedIdentifier = candidateId;
                    } else {
                        wipe(candidateId);
                    }
                }
            }
            if (hasRealExisting) {
                if (hasBytes(matchedIdentifier)) {
                    return PushResolution.authExisting(matchedIdentifier);
                }
                byte[] fresh = generateFreshIdentifier(acctSession);
                try {
                    return PushResolution.authExisting(fresh);
                } finally {
                    wipe(fresh);
                }
            }
            byte[] fresh = generateFreshIdentifier(acctSession);
            try {
                return PushResolution.newAccount(fresh);
            } finally {
                wipe(fresh);
            }
        } finally {
            wipe(matchedIdentifier);
            destroyRecords(existing);
        }
    }

    synchronized byte[] resolveDeleteIdentifier(
            WatchAccountSession acctSession,
            WatchAccountSyncIpcCodec.Request req) {
        requireAlive();
        if (acctSession == null || req == null || req.isDestroyed()) {
            throw new IllegalArgumentException("Missing Watch account delete resolution inputs");
        }
        byte[] explicitTarget = req.targetIdentifierUtf8();
        if (hasBytes(explicitTarget)) {
            return explicitTarget;
        }
        wipe(explicitTarget);

        List<WatchAccountsInfoCodec.AccountRecord> existing =
                acctSession.copyAccountsByType(req.accountType());
        try {
            List<WatchAccountsInfoCodec.AccountRecord> realExisting = new ArrayList<>(existing.size());
            for (WatchAccountsInfoCodec.AccountRecord record : existing) {
                if (!record.isLocalITunesStorePlaceholder()) {
                    realExisting.add(record);
                }
            }
            for (WatchAccountsInfoCodec.AccountRecord record : realExisting) {
                if (matchesIdentity(record, req)) {
                    byte[] id = record.identifierUtf8();
                    if (hasBytes(id)) {
                        return id;
                    }
                    wipe(id);
                }
            }
            if (!hasAnyIdentityKey(req) && realExisting.size() == 1) {
                byte[] id = realExisting.get(0).identifierUtf8();
                if (hasBytes(id)) {
                    return id;
                }
                wipe(id);
            }
            return generateFreshIdentifier(acctSession);
        } finally {
            destroyRecords(existing);
        }
    }

    synchronized boolean tryBeginOutbound(
            UUID requestId,
            UUID idn,
            WatchAccountSyncIpcCodec.Operation op,
            String accountType,
            String command,
            long nowElapsedMs,
            long nowWallMs) {
        if (destroyed || pendingIdn != null) {
            return false;
        }
        if (requestId == null || idn == null || op == null || !WatchAccountSyncCodec.isValidCommand(command)) {
            throw new IllegalArgumentException("Invalid Watch account sync outbound metadata");
        }
        pendingRequestId = requestId;
        pendingIdn = idn;
        pendingOperation = op;
        pendingAccountType = accountType;
        pendingCommand = command;
        pendingSentElapsedMs = nowElapsedMs;

        lastOperation = op.name();
        lastAccountType = accountType;
        lastCommand = command;
        lastReplySuccess = null;
        lastErrorDomain = null;
        lastErrorCode = null;
        lastErrorReason = null;
        lastErrorChain = null;
        verificationPending = false;
        state = WatchAccountSyncCodec.SyncState.SYNCING;
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return true;
    }

    synchronized void recordLocalFailure(
            WatchAccountSyncIpcCodec.Operation op,
            String accountType,
            String errorReason,
            long nowWallMs) {
        if (destroyed) {
            return;
        }
        if (op != null) {
            lastOperation = op.name();
        }
        if (accountType != null) {
            lastAccountType = accountType;
        }
        lastReplySuccess = null;
        lastErrorDomain = null;
        lastErrorCode = null;
        lastErrorChain = null;
        lastErrorReason = WatchAccountsInfoCodec.isValidErrorCode(errorReason)
                ? errorReason
                : "LOCAL_FAILURE";
        if (pendingIdn == null) {
            state = pendingPromptIdn != null
                    ? WatchAccountSyncCodec.SyncState.PROMPT_PENDING
                    : WatchAccountSyncCodec.SyncState.FAILED;
        }
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
    }

    synchronized void recordSendFailure(UUID idn, String errorReason, long nowWallMs) {
        if (destroyed || idn == null || pendingIdn == null || !pendingIdn.equals(idn)) {
            return;
        }
        restoreLastMetadataFromPending();
        clearPendingOutbound();
        lastReplySuccess = null;
        lastErrorDomain = null;
        lastErrorCode = null;
        lastErrorChain = null;
        lastErrorReason = WatchAccountsInfoCodec.isValidErrorCode(errorReason)
                ? errorReason
                : "SEND_FAILED";
        verificationPending = false;
        state = pendingPromptIdn != null
                ? WatchAccountSyncCodec.SyncState.PROMPT_PENDING
                : WatchAccountSyncCodec.SyncState.FAILED;
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
    }

    synchronized ReplyOutcome recordReply(WatchAccountSyncCodec.DecodedMessage reply, long nowWallMs) {
        if (destroyed
                || reply == null
                || !reply.isReply()
                || pendingIdn == null
                || !pendingIdn.equals(reply.sentMessageId())) {
            return new ReplyOutcome(false, null, false, false);
        }
        UUID completedReqId = pendingRequestId;
        restoreLastMetadataFromPending();
        clearPendingOutbound();

        boolean ok = Boolean.TRUE.equals(reply.success());
        lastReplySuccess = Boolean.valueOf(ok);
        if (ok) {
            lastErrorDomain = null;
            lastErrorCode = null;
            lastErrorReason = null;
            lastErrorChain = null;
            verificationPending = true;
        } else {
            boolean accountAlreadyExists = WatchAccountSyncCodec.AC_ERROR_DOMAIN.equals(reply.errorDomain())
                    && Long.valueOf(WatchAccountSyncCodec.AC_ERROR_ACCOUNT_ALREADY_EXISTS)
                            .equals(reply.errorCode());
            lastErrorDomain = reply.errorDomain();
            lastErrorCode = clampSafeJsonInt(reply.errorCode());
            lastErrorReason = accountAlreadyExists ? "ACCOUNT_ALREADY_EXISTS" : "WATCH_REJECTED";
            lastErrorChain = reply.underlyingErrorChain();
            verificationPending = false;
        }
        state = pendingPromptIdn != null
                ? WatchAccountSyncCodec.SyncState.PROMPT_PENDING
                : (ok ? WatchAccountSyncCodec.SyncState.SYNCED : WatchAccountSyncCodec.SyncState.FAILED);
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return new ReplyOutcome(true, completedReqId, ok, ok);
    }

    synchronized PromptRegistration recordIncomingPrompt(
            UUID idn,
            String accountType,
            boolean needsReply,
            long nowElapsedMs,
            long nowWallMs) {
        requireAlive();
        Objects.requireNonNull(idn, "Missing Watch prompt idn");
        UUID superseded = (pendingPromptIdn != null && pendingPromptNeedsReply && !pendingPromptIdn.equals(idn))
                ? pendingPromptIdn
                : null;
        long clampedWall = BridgeCodecSupport.clampEpochMs(nowWallMs);
        pendingPromptIdn = idn;
        pendingPromptAccountType = WatchAccountsInfoCodec.isValidAccountType(accountType)
                ? accountType
                : "unknown";
        pendingPromptNeedsReply = needsReply;
        pendingPromptReceivedElapsedMs = nowElapsedMs;
        pendingPromptObservedAtMs = clampedWall;
        if (pendingIdn == null) {
            state = WatchAccountSyncCodec.SyncState.PROMPT_PENDING;
        }
        advanceObservedAt(clampedWall);
        revision++;
        return new PromptRegistration(superseded);
    }

    synchronized boolean consumePendingPrompt(UUID promptIdn, long nowWallMs) {
        if (destroyed || promptIdn == null || pendingPromptIdn == null
                || !pendingPromptIdn.equals(promptIdn)) {
            return false;
        }
        clearPendingPrompt();
        if (pendingIdn == null && state == WatchAccountSyncCodec.SyncState.PROMPT_PENDING) {
            state = settledStateWithoutPrompt();
        }
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return true;
    }

    synchronized boolean onAccountsInventoryRefreshed(long nowWallMs) {
        if (destroyed || !verificationPending) {
            return false;
        }
        verificationPending = false;
        advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
        revision++;
        return true;
    }

    synchronized PollOutcome poll(long nowElapsedMs, long nowWallMs) {
        if (destroyed) {
            return new PollOutcome(false, null, null);
        }
        boolean changed = false;
        UUID timedOutReq = null;
        UUID timedOutPrompt = null;

        if (pendingIdn != null && isTimedOut(pendingSentElapsedMs, nowElapsedMs, SYNC_TIMEOUT_MS)) {
            timedOutReq = pendingRequestId;
            restoreLastMetadataFromPending();
            clearPendingOutbound();
            lastReplySuccess = null;
            lastErrorDomain = null;
            lastErrorCode = null;
            lastErrorChain = null;
            lastErrorReason = "SYNC_TIMEOUT";
            verificationPending = false;
            state = pendingPromptIdn != null
                    ? WatchAccountSyncCodec.SyncState.PROMPT_PENDING
                    : WatchAccountSyncCodec.SyncState.FAILED;
            changed = true;
        }
        if (pendingPromptIdn != null
                && isTimedOut(pendingPromptReceivedElapsedMs, nowElapsedMs, PROMPT_TIMEOUT_MS)) {
            if (pendingPromptNeedsReply) {
                timedOutPrompt = pendingPromptIdn;
            }
            clearPendingPrompt();
            if (pendingIdn == null && state == WatchAccountSyncCodec.SyncState.PROMPT_PENDING) {
                state = settledStateWithoutPrompt();
            }
            changed = true;
        }
        if (changed) {
            advanceObservedAt(BridgeCodecSupport.clampEpochMs(nowWallMs));
            revision++;
        }
        return new PollOutcome(changed, timedOutReq, timedOutPrompt);
    }

    synchronized WatchAccountSyncCodec.SyncSnapshot snapshot() {
        return new WatchAccountSyncCodec.SyncSnapshot(
                WatchAccountSyncCodec.VERSION,
                pairId,
                epoch,
                revision,
                observedAtMs,
                destroyed ? WatchAccountSyncCodec.SyncState.IDLE : state,
                destroyed ? null : lastOperation,
                destroyed ? null : lastAccountType,
                destroyed ? null : lastCommand,
                destroyed ? null : lastReplySuccess,
                destroyed ? null : lastErrorDomain,
                destroyed ? null : lastErrorCode,
                destroyed ? null : lastErrorReason,
                destroyed ? null : pendingPromptIdn,
                destroyed ? null : pendingPromptAccountType,
                destroyed ? 0L : pendingPromptObservedAtMs,
                !destroyed && verificationPending,
                destroyed ? null : lastErrorChain);
    }

    synchronized void destroy() {
        destroyed = true;
        state = WatchAccountSyncCodec.SyncState.IDLE;
        lastOperation = null;
        lastAccountType = null;
        lastCommand = null;
        lastReplySuccess = null;
        lastErrorDomain = null;
        lastErrorCode = null;
        lastErrorReason = null;
        lastErrorChain = null;
        verificationPending = false;
        clearPendingOutbound();
        clearPendingPrompt();
    }

    @Override
    public void close() {
        destroy();
    }

    @Override
    public String toString() {
        return "WatchAccountSyncSession[values withheld]";
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private void requireAlive() {
        if (destroyed) {
            throw new IllegalStateException("WatchAccountSyncSession is destroyed");
        }
    }

    private void restoreLastMetadataFromPending() {
        lastOperation = pendingOperation != null ? pendingOperation.name() : lastOperation;
        lastAccountType = pendingAccountType;
        lastCommand = pendingCommand;
    }

    private void clearPendingOutbound() {
        pendingRequestId = null;
        pendingIdn = null;
        pendingOperation = null;
        pendingAccountType = null;
        pendingCommand = null;
        pendingSentElapsedMs = 0L;
    }

    private void clearPendingPrompt() {
        pendingPromptIdn = null;
        pendingPromptAccountType = null;
        pendingPromptNeedsReply = false;
        pendingPromptReceivedElapsedMs = 0L;
        pendingPromptObservedAtMs = 0L;
    }

    private WatchAccountSyncCodec.SyncState settledStateWithoutPrompt() {
        if (Boolean.TRUE.equals(lastReplySuccess)) {
            return WatchAccountSyncCodec.SyncState.SYNCED;
        }
        if (lastErrorReason != null) {
            return WatchAccountSyncCodec.SyncState.FAILED;
        }
        return WatchAccountSyncCodec.SyncState.IDLE;
    }

    private void advanceObservedAt(long clampedWallMs) {
        if (clampedWallMs > observedAtMs) {
            observedAtMs = clampedWallMs;
        }
    }

    private static Long clampSafeJsonInt(Long value) {
        if (value == null) {
            return null;
        }
        long v = value.longValue();
        if (v < -BridgeCodecSupport.MAX_SAFE_JSON_INT) {
            return -BridgeCodecSupport.MAX_SAFE_JSON_INT;
        }
        if (v > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
            return BridgeCodecSupport.MAX_SAFE_JSON_INT;
        }
        return value;
    }

    private static boolean isTimedOut(long startElapsedMs, long nowElapsedMs, long timeoutMs) {
        return nowElapsedMs < startElapsedMs || nowElapsedMs - startElapsedMs >= timeoutMs;
    }

    private static byte[] generateFreshIdentifier(WatchAccountSession acctSession) {
        for (int attempt = 0; attempt < MAX_UUID_GENERATION_ATTEMPTS; attempt++) {
            byte[] candidate = UUID.randomUUID()
                    .toString()
                    .toUpperCase(Locale.ROOT)
                    .getBytes(StandardCharsets.US_ASCII);
            if (!acctSession.hasIdentifier(candidate)) {
                return candidate;
            }
            wipe(candidate);
        }
        throw new IllegalStateException("Unable to allocate unique Watch account identifier");
    }

    private static boolean matchesIdentity(
            WatchAccountsInfoCodec.AccountRecord existing,
            WatchAccountSyncIpcCodec.Request req) {
        byte[] exAlt = null;
        byte[] reqAlt = null;
        byte[] exDsid = null;
        byte[] reqDsid = null;
        byte[] exUser = null;
        byte[] reqUser = null;
        try {
            exAlt = existing.altDsidUtf8();
            reqAlt = req.altDsidUtf8();
            if (hasBytes(exAlt) && hasBytes(reqAlt)) {
                return constantTimeAsciiEqualsIgnoreCase(exAlt, reqAlt);
            }
            exDsid = existing.dsidUtf8();
            reqDsid = req.dsidUtf8();
            if (hasBytes(exDsid) && hasBytes(reqDsid)) {
                return MessageDigest.isEqual(exDsid, reqDsid);
            }
            exUser = existing.usernameUtf8();
            reqUser = req.appleIdUtf8();
            if (hasBytes(exUser) && hasBytes(reqUser)) {
                return constantTimeAsciiEqualsIgnoreCase(exUser, reqUser);
            }
            return false;
        } finally {
            wipe(exAlt);
            wipe(reqAlt);
            wipe(exDsid);
            wipe(reqDsid);
            wipe(exUser);
            wipe(reqUser);
        }
    }

    private static boolean hasAnyIdentityKey(WatchAccountSyncIpcCodec.Request req) {
        byte[] alt = req.altDsidUtf8();
        byte[] dsid = req.dsidUtf8();
        byte[] user = req.appleIdUtf8();
        try {
            return hasBytes(alt) || hasBytes(dsid) || hasBytes(user);
        } finally {
            wipe(alt);
            wipe(dsid);
            wipe(user);
        }
    }

    private static boolean constantTimeAsciiEqualsIgnoreCase(byte[] a, byte[] b) {
        byte[] la = asciiLowerCopy(a);
        byte[] lb = asciiLowerCopy(b);
        try {
            return MessageDigest.isEqual(la, lb);
        } finally {
            wipe(la);
            wipe(lb);
        }
    }

    private static byte[] asciiLowerCopy(byte[] src) {
        byte[] out = new byte[src.length];
        for (int i = 0; i < src.length; i++) {
            int c = src[i] & 0xff;
            if (c >= 'A' && c <= 'Z') {
                out[i] = (byte) (c + ('a' - 'A'));
            } else {
                out[i] = (byte) c;
            }
        }
        return out;
    }

    private static void destroyRecords(List<WatchAccountsInfoCodec.AccountRecord> records) {
        for (WatchAccountsInfoCodec.AccountRecord record : records) {
            record.destroy();
        }
    }

    private static boolean hasBytes(byte[] bytes) {
        return bytes != null && bytes.length > 0;
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
