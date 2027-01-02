package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Portable, thread-safe background Apple Account authentication orchestrator shared verbatim
 * by Android ({@code :app}) and Desktop ({@code linux-watch-host} / Windows).
 *
 * <p>Coordinates {@link AppleGsaAuthSession} sign-in, HSA2 Trusted Device &amp; SMS 2FA,
 * isolated per-token {@code apptokens} minting, encrypted vault persistence, immediate
 * generation-guarded cancellation, and pairing-forget resets without ever allocating
 * immutable {@code String} secrets or logging PII. Strictly Android API 33 compatible.</p>
 */
final class AppleAccountAuthCoordinator implements AutoCloseable {
    static final int MAX_COMPANION_ANISETTE_URL_LEN = 256;
    private static final long WATCH_MATERIAL_TIMEOUT_MS = 30_000L;
    private static final long WATCH_PROXIED_BEST_EFFORT_TIMEOUT_MS = 15_000L;

    record VaultSummary(
            AppleAccountVaultCodec.SanitizedStatus status,
            boolean companionAnisetteConfigured) {
        VaultSummary {
            status = status == null ? AppleAccountVaultCodec.SanitizedStatus.signedOut() : status;
        }

        static VaultSummary signedOut() {
            return new VaultSummary(AppleAccountVaultCodec.SanitizedStatus.signedOut(), false);
        }
    }

    interface VaultBackend {
        AppleAccountVaultCodec.VaultRecord load() throws Exception;

        void save(AppleAccountVaultCodec.VaultRecord record) throws Exception;

        void clear() throws Exception;

        default VaultSummary loadSummary() throws Exception {
            try (AppleAccountVaultCodec.VaultRecord record = load()) {
                if (record == null) {
                    return VaultSummary.signedOut();
                }
                return new VaultSummary(record.sanitizedStatus(), record.hasCompanionAnisetteUrl());
            }
        }
    }

    interface WatchMaterialProvider {
        boolean isWatchConnected();

        WatchAccountsInfoCodec.WatchAkDevice fetchWatchAkDevice(long timeoutMs) throws IOException;

        WatchAnisetteCodec.AnisetteData fetchFreshWatchAnisette(long timeoutMs) throws IOException;
    }

    @FunctionalInterface
    interface StatusListener {
        void onStatusChanged(AppleAccountAuthStatusCodec.Snapshot snapshot);
    }

    record CommandReceipt(boolean accepted, String errorCode) {
        static CommandReceipt acceptedReceipt() {
            return new CommandReceipt(true, null);
        }

        static CommandReceipt rejected(String errorCode) {
            return new CommandReceipt(false, errorCode);
        }
    }

    private static final class ResolvedAnisetteSources implements AutoCloseable {
        final WatchAccountsInfoCodec.WatchAkDevice watchDevice;
        final AppleGsaAuthSession.AnisetteSource watchAnisetteSource;
        final AppleGsaAuthSession.AnisetteSource companionAnisetteSource;
        final String immediateErrorCode;

        ResolvedAnisetteSources(
                WatchAccountsInfoCodec.WatchAkDevice watchDevice,
                AppleGsaAuthSession.AnisetteSource watchAnisetteSource,
                AppleGsaAuthSession.AnisetteSource companionAnisetteSource,
                String immediateErrorCode) {
            this.watchDevice = watchDevice;
            this.watchAnisetteSource = watchAnisetteSource;
            this.companionAnisetteSource = companionAnisetteSource;
            this.immediateErrorCode = immediateErrorCode;
        }

        @Override
        public void close() {
            if (watchDevice != null) {
                watchDevice.destroy();
            }
        }
    }

    private final VaultBackend vault;
    private final WatchMaterialProvider watchMaterialProvider;
    private final StatusListener statusListener;
    private final AppleGsaHttpClient.HttpTransport httpTransport;
    private final LongSupplier wallClockMs;
    private final SecureRandom random;
    private final Consumer<String> diagnosticLogger;
    private final ExecutorService executor;

    private final Object stateLock = new Object();
    private AppleGsaAuthSession activeSession;
    private long sessionGeneration;
    private String activeAnisetteMode;
    private byte[] activeCompanionAnisetteUrlUtf8;
    private boolean trustedDeviceChallengeSent;
    private List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> trustedPhones = List.of();
    private long revision;
    private AppleAccountAuthStatusCodec.Snapshot latestSnapshot =
            AppleAccountAuthStatusCodec.initialIdle();
    private boolean closed;
    private boolean opInFlight;

    AppleAccountAuthCoordinator(
            VaultBackend vault,
            WatchMaterialProvider watchMaterialProvider,
            StatusListener statusListener) {
        this(
                vault,
                watchMaterialProvider,
                statusListener,
                AppleGsaHttpClient.defaultTransport(),
                System::currentTimeMillis,
                new SecureRandom(),
                null);
    }

    AppleAccountAuthCoordinator(
            VaultBackend vault,
            WatchMaterialProvider watchMaterialProvider,
            StatusListener statusListener,
            Consumer<String> diagnosticLogger) {
        this(
                vault,
                watchMaterialProvider,
                statusListener,
                AppleGsaHttpClient.defaultTransport(),
                System::currentTimeMillis,
                new SecureRandom(),
                diagnosticLogger);
    }

    AppleAccountAuthCoordinator(
            VaultBackend vault,
            WatchMaterialProvider watchMaterialProvider,
            StatusListener statusListener,
            AppleGsaHttpClient.HttpTransport httpTransport,
            LongSupplier wallClockMs,
            SecureRandom random) {
        this(
                vault,
                watchMaterialProvider,
                statusListener,
                httpTransport,
                wallClockMs,
                random,
                null);
    }

    AppleAccountAuthCoordinator(
            VaultBackend vault,
            WatchMaterialProvider watchMaterialProvider,
            StatusListener statusListener,
            AppleGsaHttpClient.HttpTransport httpTransport,
            LongSupplier wallClockMs,
            SecureRandom random,
            Consumer<String> diagnosticLogger) {
        this.vault = Objects.requireNonNull(vault, "VaultBackend is required");
        this.watchMaterialProvider = Objects.requireNonNull(
                watchMaterialProvider, "WatchMaterialProvider is required");
        this.statusListener = statusListener;
        this.httpTransport = httpTransport == null ? AppleGsaHttpClient.defaultTransport() : httpTransport;
        this.wallClockMs = wallClockMs == null ? System::currentTimeMillis : wallClockMs;
        this.random = random == null ? new SecureRandom() : random;
        this.diagnosticLogger = diagnosticLogger;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "apple-account-auth");
            t.setDaemon(true);
            return t;
        });
    }

    AppleAccountAuthStatusCodec.Snapshot snapshot() {
        synchronized (stateLock) {
            return latestSnapshot;
        }
    }

    void refreshFromVaultAsync() {
        long gen;
        synchronized (stateLock) {
            if (closed || opInFlight || activeSession != null) {
                return;
            }
            gen = sessionGeneration;
        }
        try {
            executor.execute(() -> runRefreshFromVault(gen));
        } catch (RejectedExecutionException ignored) {
            // Closed concurrently.
        }
    }

    private void runRefreshFromVault(long expectedGen) {
        VaultSummary summary = null;
        boolean loadFailed = false;
        try {
            summary = vault.loadSummary();
        } catch (Exception failure) {
            loadFailed = true;
            logDiagnostic("refreshFromVault", "VAULT_UNAVAILABLE", failure, null, null, null);
        }
        AppleAccountAuthStatusCodec.Snapshot next;
        synchronized (stateLock) {
            if (closed || expectedGen != sessionGeneration || opInFlight || activeSession != null) {
                return;
            }
            revision++;
            latestSnapshot = loadFailed
                    ? withErrorSnapshotLocked(null, false, "VAULT_UNAVAILABLE", null)
                    : snapshotFromVaultSummary(revision, summary);
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    CommandReceipt beginSignIn(
            byte[] appleIdUtf8,
            byte[] passwordUtf8,
            String anisetteModeStr,
            String companionAnisetteUrl) {
        byte[] appleIdCopy = null;
        byte[] passwordCopy = null;
        byte[] companionUrlCopy = null;
        boolean handedOff = false;
        try {
            if (appleIdUtf8 == null || appleIdUtf8.length == 0
                    || appleIdUtf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                    || passwordUtf8 == null || passwordUtf8.length == 0
                    || passwordUtf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return CommandReceipt.rejected("INVALID_ARGUMENT");
            }
            appleIdCopy = appleIdUtf8.clone();
            passwordCopy = passwordUtf8.clone();
            if (!WatchAccountsInfoCodec.isValidUtf8(appleIdCopy, 0, appleIdCopy.length)
                    || !WatchAccountsInfoCodec.isValidUtf8(passwordCopy, 0, passwordCopy.length)) {
                return CommandReceipt.rejected("INVALID_ARGUMENT");
            }

            String canonicalMode;
            try {
                canonicalMode = AppleAccountAuthStatusCodec.normalizeAnisetteMode(anisetteModeStr);
            } catch (IllegalArgumentException invalid) {
                return CommandReceipt.rejected("INVALID_ANISETTE_MODE");
            }
            if (canonicalMode == null) {
                return CommandReceipt.rejected("INVALID_ANISETTE_MODE");
            }
            AppleGsaAuthSession.AnisetteMode sessionMode =
                    AppleAccountAuthStatusCodec.ANISETTE_MODE_WATCH_DIRECT.equals(canonicalMode)
                            ? AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT
                            : AppleGsaAuthSession.AnisetteMode.COMPANION_PROXIED;

            URI companionUri = null;
            if (sessionMode == AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT) {
                if (!watchMaterialProvider.isWatchConnected()) {
                    return CommandReceipt.rejected("WATCH_NOT_CONNECTED");
                }
            } else {
                companionUri = parseAndValidateCompanionAnisetteUrl(companionAnisetteUrl);
                if (companionUri == null) {
                    return CommandReceipt.rejected("INVALID_ANISETTE_URL");
                }
                companionUrlCopy = companionAnisetteUrl.trim().getBytes(StandardCharsets.UTF_8);
            }

            AppleGsaAuthSession staleSession;
            AppleAccountAuthStatusCodec.Snapshot signingInSnap;
            long gen;
            synchronized (stateLock) {
                if (closed) {
                    return CommandReceipt.rejected("CLOSED");
                }
                if (opInFlight) {
                    return CommandReceipt.rejected("BUSY");
                }
                gen = ++sessionGeneration;
                staleSession = clearActiveSessionStateLocked(false);
                activeCompanionAnisetteUrlUtf8 = companionUrlCopy == null ? null : companionUrlCopy.clone();
                activeAnisetteMode = canonicalMode;
                opInFlight = true;
                revision++;
                latestSnapshot = signingInSnapshotLocked(canonicalMode, companionUrlCopy != null);
                signingInSnap = latestSnapshot;
            }
            if (staleSession != null) {
                staleSession.destroy();
            }
            notifyListener(signingInSnap);

            final byte[] taskAppleId = appleIdCopy;
            final byte[] taskPassword = passwordCopy;
            final byte[] taskCompanionUrl = companionUrlCopy;
            final URI taskCompanionUri = companionUri;
            final long taskGen = gen;
            try {
                executor.execute(() -> runBeginSignIn(
                        taskGen,
                        taskAppleId,
                        taskPassword,
                        sessionMode,
                        canonicalMode,
                        taskCompanionUri,
                        taskCompanionUrl));
                handedOff = true;
                return CommandReceipt.acceptedReceipt();
            } catch (RejectedExecutionException shutdown) {
                synchronized (stateLock) {
                    if (taskGen == sessionGeneration) {
                        opInFlight = false;
                        BridgeCodecSupport.wipe(activeCompanionAnisetteUrlUtf8);
                        activeCompanionAnisetteUrlUtf8 = null;
                    }
                }
                return CommandReceipt.rejected("CLOSED");
            }
        } finally {
            if (!handedOff) {
                BridgeCodecSupport.wipe(appleIdCopy);
                BridgeCodecSupport.wipe(passwordCopy);
                BridgeCodecSupport.wipe(companionUrlCopy);
            }
        }
    }

    private void runBeginSignIn(
            long gen,
            byte[] appleIdUtf8,
            byte[] passwordUtf8,
            AppleGsaAuthSession.AnisetteMode mode,
            String canonicalMode,
            URI companionUri,
            byte[] companionUrlUtf8) {
        char[] appleIdChars = null;
        char[] passwordChars = null;
        byte[] localDeviceUuidUtf8 = null;
        ResolvedAnisetteSources anisetteSources = null;
        AppleGsaAuthSession.Config config = null;
        AppleGsaAuthSession session = null;
        boolean sessionKeptFor2fa = false;
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            appleIdChars = decodeUtf8ToChars(appleIdUtf8);
            passwordChars = decodeUtf8ToChars(passwordUtf8);
            BridgeCodecSupport.wipe(appleIdUtf8);
            BridgeCodecSupport.wipe(passwordUtf8);

            localDeviceUuidUtf8 = loadOrGenerateLocalDeviceUuid();
            if (!isCurrentGeneration(gen)) {
                return;
            }

            anisetteSources = resolveAnisetteSources(mode, companionUri);
            if (anisetteSources.immediateErrorCode != null) {
                publishAuthErrorIfCurrent(gen, anisetteSources.immediateErrorCode, null, true);
                return;
            }
            if (!isCurrentGeneration(gen)) {
                return;
            }

            config = new AppleGsaAuthSession.Config(
                    mode,
                    anisetteSources.watchAnisetteSource,
                    anisetteSources.companionAnisetteSource,
                    anisetteSources.watchDevice,
                    localDeviceUuidUtf8,
                    null,
                    null,
                    null,
                    false,
                    wallClockMs,
                    random,
                    httpTransport);
            session = new AppleGsaAuthSession(config);
            config.close();
            config = null;

            // Store activeSession BEFORE blocking on network so cancelSignIn() can destroy it immediately.
            synchronized (stateLock) {
                if (closed || gen != sessionGeneration) {
                    session.destroy();
                    session = null;
                    return;
                }
                activeSession = session;
            }

            AppleGsaAuthSession.AuthOutcome outcome = session.beginSignIn(appleIdChars, passwordChars);
            BridgeCodecSupport.wipe(appleIdChars);
            appleIdChars = null;
            BridgeCodecSupport.wipe(passwordChars);
            passwordChars = null;

            if (!isCurrentGeneration(gen)) {
                return;
            }

            if (outcome instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired) {
                sessionKeptFor2fa = true;
                handleTwoFactorRequiredAfterSrp(gen, session, canonicalMode, companionUrlUtf8 != null);
                return;
            }

            if (outcome instanceof AppleGsaAuthSession.AuthOutcome.Authenticated) {
                finalizeAuthenticatedSession(gen, session, companionUrlUtf8);
            }
        } catch (AppleGsaAuthSession.AuthException authError) {
            logDiagnostic("beginSignIn", authError.errorCode().name(), authError,
                    authError.httpStatusCode(), authError.appleErrorCode(), null,
                    mode, session != null ? session.lastDiagnosticPhase() : null);
            publishAuthErrorIfCurrent(
                    gen,
                    authError.errorCode().name(),
                    authError.appleErrorCode(),
                    true);
        } catch (IOException ioError) {
            String errCode = mapSessionIoError(mode, ioError);
            logDiagnostic("beginSignIn", errCode, ioError, null, null, null,
                    mode, session != null ? session.lastDiagnosticPhase() : null);
            publishAuthErrorIfCurrent(gen, errCode, null, true);
        } catch (Exception unexpected) {
            logDiagnostic("beginSignIn", "AUTH_FAILED", unexpected, null, null, null,
                    mode, session != null ? session.lastDiagnosticPhase() : null);
            publishAuthErrorIfCurrent(gen, "AUTH_FAILED", null, true);
        } finally {
            BridgeCodecSupport.wipe(appleIdUtf8);
            BridgeCodecSupport.wipe(passwordUtf8);
            BridgeCodecSupport.wipe(companionUrlUtf8);
            BridgeCodecSupport.wipe(appleIdChars);
            BridgeCodecSupport.wipe(passwordChars);
            BridgeCodecSupport.wipe(localDeviceUuidUtf8);
            if (anisetteSources != null) {
                anisetteSources.close();
            }
            if (config != null) {
                config.close();
            }
            if (!sessionKeptFor2fa && session != null) {
                synchronized (stateLock) {
                    if (activeSession == session) {
                        activeSession = null;
                    }
                }
                session.destroy();
            }
            synchronized (stateLock) {
                if (gen == sessionGeneration) {
                    opInFlight = false;
                }
            }
        }
    }

    private byte[] loadOrGenerateLocalDeviceUuid() {
        byte[] localDeviceUuidUtf8 = null;
        // Best-effort preserve localDeviceUuidUtf8 from an existing vault; corrupt vault
        // must never prevent a clean recovery sign-in.
        try (AppleAccountVaultCodec.VaultRecord existing = vault.load()) {
            if (existing != null) {
                localDeviceUuidUtf8 = existing.localDeviceUuidUtf8();
            }
        } catch (Exception loadFailure) {
            logDiagnostic("loadLocalDeviceUuid", "VAULT_UNAVAILABLE", loadFailure, null, null, null);
            localDeviceUuidUtf8 = null;
        }
        if (localDeviceUuidUtf8 == null || localDeviceUuidUtf8.length == 0) {
            return UUID.randomUUID().toString()
                    .toUpperCase(Locale.ROOT)
                    .getBytes(StandardCharsets.US_ASCII);
        }
        return localDeviceUuidUtf8;
    }

    private ResolvedAnisetteSources resolveAnisetteSources(
            AppleGsaAuthSession.AnisetteMode mode,
            URI companionUri) {
        if (mode == AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT) {
            try {
                WatchAccountsInfoCodec.WatchAkDevice watchDevice =
                        watchMaterialProvider.fetchWatchAkDevice(WATCH_MATERIAL_TIMEOUT_MS);
                return new ResolvedAnisetteSources(
                        watchDevice,
                        () -> watchMaterialProvider.fetchFreshWatchAnisette(WATCH_MATERIAL_TIMEOUT_MS),
                        null,
                        null);
            } catch (IOException watchError) {
                String errCode = mapWatchMaterialError(watchError);
                logDiagnostic("resolveAnisetteSources", errCode, watchError, null, null, null,
                        mode, null);
                return new ResolvedAnisetteSources(null, null, null, errCode);
            }
        }
        AppleGsaAuthSession.AnisetteSource companionSource = () -> {
            try (AppleGsaHttpClient.CompanionAnisetteSnapshot snap =
                         AppleGsaHttpClient.fetchCompanionAnisette(companionUri, httpTransport)) {
                return snap.copyAnisetteData();
            }
        };
        WatchAccountsInfoCodec.WatchAkDevice watchDevice = null;
        if (watchMaterialProvider.isWatchConnected()) {
            try {
                watchDevice = watchMaterialProvider.fetchWatchAkDevice(WATCH_PROXIED_BEST_EFFORT_TIMEOUT_MS);
            } catch (IOException watchError) {
                logDiagnostic("resolveAnisetteSources_watchAkDevice",
                        mapWatchMaterialError(watchError), watchError, null, null, null,
                        mode, null);
                watchDevice = null;
            }
        }
        // Mid-2FA Watch disconnect must NEVER abort COMPANION_PROXIED sign-in.
        AppleGsaAuthSession.AnisetteSource watchSource = watchDevice == null
                ? null
                : () -> {
                    try {
                        return watchMaterialProvider.fetchFreshWatchAnisette(
                                WATCH_PROXIED_BEST_EFFORT_TIMEOUT_MS);
                    } catch (IOException watchError) {
                        logDiagnostic("resolveAnisetteSources_watchAnisette",
                                mapWatchMaterialError(watchError), watchError, null, null, null,
                                mode, null);
                        return null;
                    }
                };
        return new ResolvedAnisetteSources(watchDevice, watchSource, companionSource, null);
    }

    private void handleTwoFactorRequiredAfterSrp(
            long gen,
            AppleGsaAuthSession session,
            String canonicalMode,
            boolean companionConfigured) {
        AppleAccountAuthStatusCodec.Snapshot awaitingInitial;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            trustedDeviceChallengeSent = false;
            trustedPhones = List.of();
            revision++;
            latestSnapshot = awaitingTwoFactorSnapshotLocked(
                    canonicalMode, companionConfigured, null, null);
            awaitingInitial = latestSnapshot;
        }
        notifyListener(awaitingInitial);

        // Best-effort immediate Trusted Device challenge + trusted phones fetch.
        boolean challengeSent = false;
        List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> mappedPhones = List.of();
        try {
            List<AppleGsaAuthSession.TrustedPhoneNumber> rawPhones =
                    session.triggerTrustedDeviceChallenge();
            challengeSent = true;
            mappedPhones = mapTrustedPhones(rawPhones);
            logTrustedDeviceChallenge(session, mappedPhones.size());
        } catch (AppleGsaAuthSession.AuthException authError) {
            logDiagnostic("autoTriggerTwoFactor", authError.errorCode().name(), authError,
                    authError.httpStatusCode(), authError.appleErrorCode(), null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (IOException ioError) {
            String errCode = mapSessionIoError(session.anisetteMode(), ioError);
            logDiagnostic("autoTriggerTwoFactor", errCode, ioError, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (RuntimeException unexpected) {
            logDiagnostic("autoTriggerTwoFactor", "TWO_FACTOR_CHALLENGE_FAILED", unexpected,
                    null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        }
        AppleAccountAuthStatusCodec.Snapshot awaitingUpdated;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            trustedDeviceChallengeSent = challengeSent;
            trustedPhones = mappedPhones;
            revision++;
            latestSnapshot = awaitingTwoFactorSnapshotLocked(
                    canonicalMode, companionConfigured, null, null);
            awaitingUpdated = latestSnapshot;
        }
        notifyListener(awaitingUpdated);
    }

    private CommandReceipt dispatchTwoFactorOp(BiConsumer<Long, AppleGsaAuthSession> worker) {
        long gen;
        AppleGsaAuthSession session;
        synchronized (stateLock) {
            if (closed) {
                return CommandReceipt.rejected("CLOSED");
            }
            if (opInFlight) {
                return CommandReceipt.rejected("BUSY");
            }
            if (activeSession == null
                    || latestSnapshot.phase() != AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR) {
                return CommandReceipt.rejected("NO_ACTIVE_TWO_FACTOR");
            }
            gen = sessionGeneration;
            session = activeSession;
            opInFlight = true;
        }
        try {
            executor.execute(() -> worker.accept(gen, session));
            return CommandReceipt.acceptedReceipt();
        } catch (RejectedExecutionException shutdown) {
            synchronized (stateLock) {
                if (gen == sessionGeneration) {
                    opInFlight = false;
                }
            }
            return CommandReceipt.rejected("CLOSED");
        }
    }

    private void publishAwaitingTwoFactorOutcome(
            long gen,
            boolean markChallengeSent,
            List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> phones,
            String errorCode,
            Long serverErrorCode) {
        AppleAccountAuthStatusCodec.Snapshot next;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            if (markChallengeSent) {
                trustedDeviceChallengeSent = true;
                if (phones != null) {
                    trustedPhones = phones;
                }
            }
            revision++;
            latestSnapshot = awaitingTwoFactorSnapshotLocked(
                    activeAnisetteMode, activeCompanionAnisetteUrlUtf8 != null,
                    errorCode, serverErrorCode);
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    CommandReceipt triggerTwoFactorChallenge() {
        return dispatchTwoFactorOp(this::runTriggerTwoFactor);
    }

    private void runTriggerTwoFactor(long gen, AppleGsaAuthSession session) {
        String errorCode = null;
        Long serverErrorCode = null;
        boolean sent = false;
        List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> phones = null;
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            List<AppleGsaAuthSession.TrustedPhoneNumber> raw = session.triggerTrustedDeviceChallenge();
            sent = true;
            phones = mapTrustedPhones(raw);
            logTrustedDeviceChallenge(session, phones.size());
        } catch (AppleGsaAuthSession.AuthException authError) {
            errorCode = authError.errorCode().name();
            serverErrorCode = authError.appleErrorCode();
            logDiagnostic("triggerTwoFactor", errorCode, authError,
                    authError.httpStatusCode(), serverErrorCode, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (IOException ioError) {
            errorCode = mapSessionIoError(session.anisetteMode(), ioError);
            logDiagnostic("triggerTwoFactor", errorCode, ioError, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (Exception unexpected) {
            errorCode = "TWO_FACTOR_CHALLENGE_FAILED";
            logDiagnostic("triggerTwoFactor", errorCode, unexpected, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        }
        publishAwaitingTwoFactorOutcome(gen, sent, phones, errorCode, serverErrorCode);
    }

    CommandReceipt submitTwoFactorCode(byte[] codeUtf8) {
        return submitSecondFactorCodeInternal(false, -1, codeUtf8);
    }

    CommandReceipt requestSmsCode(int phoneId) {
        if (phoneId < 0) {
            return CommandReceipt.rejected("INVALID_PHONE_ID");
        }
        return dispatchTwoFactorOp((gen, session) -> runRequestSmsCode(gen, session, phoneId));
    }

    private void runRequestSmsCode(long gen, AppleGsaAuthSession session, int phoneId) {
        String errorCode = null;
        Long serverErrorCode = null;
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            session.requestSmsCode(phoneId);
        } catch (AppleGsaAuthSession.AuthException authError) {
            errorCode = authError.errorCode().name();
            serverErrorCode = authError.appleErrorCode();
            logDiagnostic("requestSmsCode", errorCode, authError,
                    authError.httpStatusCode(), serverErrorCode, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (IOException ioError) {
            errorCode = mapSessionIoError(session.anisetteMode(), ioError);
            logDiagnostic("requestSmsCode", errorCode, ioError, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        } catch (Exception unexpected) {
            errorCode = "SMS_REQUEST_FAILED";
            logDiagnostic("requestSmsCode", errorCode, unexpected, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
        }
        publishAwaitingTwoFactorOutcome(gen, false, null, errorCode, serverErrorCode);
    }

    CommandReceipt submitSmsCode(int phoneId, byte[] codeUtf8) {
        if (phoneId < 0) {
            return CommandReceipt.rejected("INVALID_PHONE_ID");
        }
        return submitSecondFactorCodeInternal(true, phoneId, codeUtf8);
    }

    private CommandReceipt submitSecondFactorCodeInternal(
            boolean smsMode, int phoneId, byte[] codeUtf8) {
        byte[] codeCopy = null;
        byte[] companionUrlCopy = null;
        boolean handedOff = false;
        try {
            if (!isSixAsciiDigits(codeUtf8)) {
                return CommandReceipt.rejected("INVALID_TWO_FACTOR_CODE");
            }
            codeCopy = codeUtf8.clone();

            long gen;
            AppleGsaAuthSession session;
            AppleAccountAuthStatusCodec.Snapshot verifyingSnap;
            synchronized (stateLock) {
                if (closed) {
                    return CommandReceipt.rejected("CLOSED");
                }
                if (opInFlight) {
                    return CommandReceipt.rejected("BUSY");
                }
                if (activeSession == null
                        || latestSnapshot.phase() != AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR) {
                    return CommandReceipt.rejected("NO_ACTIVE_TWO_FACTOR");
                }
                gen = sessionGeneration;
                session = activeSession;
                companionUrlCopy = activeCompanionAnisetteUrlUtf8 == null
                        ? null : activeCompanionAnisetteUrlUtf8.clone();
                opInFlight = true;
                revision++;
                latestSnapshot = twoFactorPhaseSnapshotLocked(
                        AppleAccountAuthStatusCodec.AuthPhase.VERIFYING_TWO_FACTOR,
                        activeAnisetteMode,
                        companionUrlCopy != null,
                        null,
                        null);
                verifyingSnap = latestSnapshot;
            }
            notifyListener(verifyingSnap);

            final byte[] taskCode = codeCopy;
            final byte[] taskCompanionUrl = companionUrlCopy;
            final long taskGen = gen;
            try {
                executor.execute(() -> runSubmitSecondFactorCode(
                        taskGen, session, smsMode, phoneId, taskCode, taskCompanionUrl));
                handedOff = true;
                return CommandReceipt.acceptedReceipt();
            } catch (RejectedExecutionException shutdown) {
                synchronized (stateLock) {
                    if (taskGen == sessionGeneration) {
                        opInFlight = false;
                    }
                }
                return CommandReceipt.rejected("CLOSED");
            }
        } finally {
            if (!handedOff) {
                BridgeCodecSupport.wipe(codeCopy);
                BridgeCodecSupport.wipe(companionUrlCopy);
            }
        }
    }

    private void runSubmitSecondFactorCode(
            long gen,
            AppleGsaAuthSession session,
            boolean smsMode,
            int phoneId,
            byte[] codeUtf8,
            byte[] companionUrlUtf8) {
        char[] codeChars = null;
        String diagStage = smsMode ? "submitSmsCode" : "submitTwoFactorCode";
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            codeChars = decodeUtf8ToChars(codeUtf8);
            BridgeCodecSupport.wipe(codeUtf8);
            if (smsMode) {
                session.submitSmsCode(phoneId, codeChars);
            } else {
                session.submitTrustedDeviceCode(codeChars);
            }
            BridgeCodecSupport.wipe(codeChars);
            codeChars = null;
            if (!isCurrentGeneration(gen)) {
                return;
            }
            finalizeAuthenticatedSession(gen, session, companionUrlUtf8);
        } catch (AppleGsaAuthSession.AuthException authError) {
            logDiagnostic(diagStage, authError.errorCode().name(), authError,
                    authError.httpStatusCode(), authError.appleErrorCode(), null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
            boolean retryableCode =
                    authError.errorCode() == AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE
                            || Long.valueOf(-21669L).equals(authError.appleErrorCode())
                            || authError.errorCode() == AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF;
            if (retryableCode) {
                publishAwaitingTwoFactorOutcome(
                        gen, false, null, authError.errorCode().name(), authError.appleErrorCode());
            } else {
                publishAuthErrorIfCurrent(
                        gen, authError.errorCode().name(), authError.appleErrorCode(), true);
            }
        } catch (IOException ioError) {
            String errCode = mapSessionIoError(session.anisetteMode(), ioError);
            logDiagnostic(diagStage, errCode, ioError, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
            publishAuthErrorIfCurrent(gen, errCode, null, true);
        } catch (Exception unexpected) {
            logDiagnostic(diagStage, "TWO_FACTOR_VERIFY_FAILED", unexpected, null, null, null,
                    session.anisetteMode(), session.lastDiagnosticPhase(),
                    session.secondaryActionDiagnosticTag());
            publishAuthErrorIfCurrent(gen, "TWO_FACTOR_VERIFY_FAILED", null, true);
        } finally {
            BridgeCodecSupport.wipe(codeUtf8);
            BridgeCodecSupport.wipe(companionUrlUtf8);
            BridgeCodecSupport.wipe(codeChars);
            synchronized (stateLock) {
                if (gen == sessionGeneration) {
                    opInFlight = false;
                }
            }
        }
    }

    private void finalizeAuthenticatedSession(
            long gen,
            AppleGsaAuthSession session,
            byte[] companionUrlUtf8) {
        logPost2faSummary("preAppTokens", session);
        // Best-effort isolated per-token minting when session keys permit apptokens.
        if (session.hasAppTokensSessionKeys()) {
            String[] wanted = new String[]{
                    AppleAccountVaultCodec.TOKEN_PET,
                    AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH,
                    AppleAccountVaultCodec.TOKEN_PLT,
                    AppleAccountVaultCodec.TOKEN_IDMSDATA
            };
            for (int i = 0; i < wanted.length; i++) {
                AppleAccountVaultCodec.SanitizedStatus cur = session.sanitizedStatus();
                if (hasWantedAppToken(cur, wanted[i])) {
                    continue;
                }
                if (!isCurrentGeneration(gen)) {
                    return;
                }
                try {
                    session.fetchAppTokens(List.of(wanted[i]));
                } catch (AppleGsaAuthSession.AuthException authError) {
                    logDiagnostic("fetchAppTokens", authError.errorCode().name(), authError,
                            authError.httpStatusCode(), authError.appleErrorCode(), wanted[i],
                            session.anisetteMode(), session.lastDiagnosticPhase());
                } catch (IOException ioError) {
                    String errCode = mapSessionIoError(session.anisetteMode(), ioError);
                    logDiagnostic("fetchAppTokens", errCode, ioError, null, null, wanted[i],
                            session.anisetteMode(), session.lastDiagnosticPhase());
                } catch (RuntimeException unexpected) {
                    logDiagnostic("fetchAppTokens", "APP_TOKEN_FAILED", unexpected, null, null, wanted[i],
                            session.anisetteMode(), session.lastDiagnosticPhase());
                }
            }
        }
        if (!isCurrentGeneration(gen)) {
            return;
        }
        logPost2faSummary("postAppTokens", session);

        String companionUrlStr = companionUrlUtf8 != null && companionUrlUtf8.length > 0
                ? new String(companionUrlUtf8, StandardCharsets.UTF_8)
                : null;
        VaultSummary savedSummary;
        try (AppleAccountVaultCodec.VaultRecord record = session.exportVaultRecord(companionUrlStr)) {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            vault.save(record);
            savedSummary = new VaultSummary(record.sanitizedStatus(), record.hasCompanionAnisetteUrl());
        } catch (Exception saveFailure) {
            logDiagnostic("saveVault", "VAULT_SAVE_FAILED", saveFailure, null, null, null,
                    session.anisetteMode(), null);
            publishAuthErrorIfCurrent(gen, "VAULT_SAVE_FAILED", null, true);
            return;
        }

        AppleGsaAuthSession toDestroy;
        AppleAccountAuthStatusCodec.Snapshot signedInSnap = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                toDestroy = session;
            } else {
                toDestroy = clearActiveSessionStateLocked(true);
                opInFlight = false;
                revision++;
                latestSnapshot = snapshotFromVaultSummary(revision, savedSummary);
                signedInSnap = latestSnapshot;
            }
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        if (toDestroy != session) {
            session.destroy();
        }
        notifyListener(signedInSnap);
    }

    private static boolean hasWantedAppToken(
            AppleAccountVaultCodec.SanitizedStatus status, String tokenName) {
        if (AppleAccountVaultCodec.TOKEN_PET.equals(tokenName)) {
            return status.hasPet();
        }
        if (AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH.equals(tokenName)) {
            return status.hasPassbookAuth();
        }
        if (AppleAccountVaultCodec.TOKEN_PLT.equals(tokenName)) {
            return status.hasPlt();
        }
        if (AppleAccountVaultCodec.TOKEN_IDMSDATA.equals(tokenName)) {
            return status.hasIdmsData();
        }
        return false;
    }

    /**
     * Immediately cancels any in-flight sign-in / 2FA session directly under {@code stateLock}
     * without waiting behind blocked network I/O on the executor.
     */
    CommandReceipt cancelSignIn() {
        AppleGsaAuthSession toDestroy;
        AppleAccountAuthStatusCodec.Snapshot snap;
        synchronized (stateLock) {
            if (closed) {
                return CommandReceipt.rejected("CLOSED");
            }
            sessionGeneration++;
            opInFlight = false;
            toDestroy = clearActiveSessionStateLocked(true);
            revision++;
            latestSnapshot = idleSnapshot(revision, clampedNowMs());
            snap = latestSnapshot;
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        notifyListener(snap);
        refreshFromVaultAsync();
        return CommandReceipt.acceptedReceipt();
    }

    CommandReceipt signOut() {
        return signOut(null, null);
    }

    CommandReceipt signOut(Runnable beforeVaultClearHook) {
        return signOut(beforeVaultClearHook, null);
    }

    CommandReceipt signOut(Runnable beforeVaultClearHook, Runnable afterVaultClearHook) {
        AppleGsaAuthSession toDestroy;
        long gen;
        synchronized (stateLock) {
            if (closed) {
                return CommandReceipt.rejected("CLOSED");
            }
            gen = ++sessionGeneration;
            opInFlight = false;
            toDestroy = clearActiveSessionStateLocked(true);
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        try {
            executor.execute(() -> runSignOut(gen, beforeVaultClearHook, afterVaultClearHook));
            return CommandReceipt.acceptedReceipt();
        } catch (RejectedExecutionException shutdown) {
            return CommandReceipt.rejected("CLOSED");
        }
    }

    private void runSignOut(
            long gen,
            Runnable beforeVaultClearHook,
            Runnable afterVaultClearHook) {
        String clearError = null;
        try {
            if (beforeVaultClearHook != null) {
                try {
                    beforeVaultClearHook.run();
                } catch (RuntimeException hookFailure) {
                    logDiagnostic("signOutBeforeHook", "SIGN_OUT_HOOK_FAILED", hookFailure,
                            null, null, null);
                }
            }
        } finally {
            try {
                vault.clear();
            } catch (Exception failure) {
                clearError = "VAULT_CLEAR_FAILED";
                logDiagnostic("signOut", clearError, failure, null, null, null);
            } finally {
                if (afterVaultClearHook != null) {
                    try {
                        afterVaultClearHook.run();
                    } catch (RuntimeException hookFailure) {
                        logDiagnostic("signOutAfterHook", "SIGN_OUT_HOOK_FAILED", hookFailure,
                                null, null, null);
                    }
                }
            }
        }
        AppleAccountAuthStatusCodec.Snapshot next;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            revision++;
            latestSnapshot = clearError == null
                    ? idleSnapshot(revision, clampedNowMs())
                    : withErrorSnapshotLocked(null, false, clearError, null);
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    /**
     * Synchronously resets in-memory session state and publishes signed-out {@code IDLE}
     * immediately without waiting on the background executor (for pairing forget / rotation).
     */
    void onPairingForgottenSync() {
        AppleGsaAuthSession toDestroy;
        AppleAccountAuthStatusCodec.Snapshot snap;
        synchronized (stateLock) {
            sessionGeneration++;
            opInFlight = false;
            toDestroy = clearActiveSessionStateLocked(true);
            revision++;
            latestSnapshot = idleSnapshot(revision, clampedNowMs());
            snap = latestSnapshot;
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        notifyListener(snap);
    }

    @Override
    public void close() {
        AppleGsaAuthSession toDestroy;
        synchronized (stateLock) {
            closed = true;
            sessionGeneration++;
            opInFlight = false;
            toDestroy = clearActiveSessionStateLocked(true);
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        executor.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Snapshot Builders & State Helpers
    // -------------------------------------------------------------------------

    private AppleGsaAuthSession clearActiveSessionStateLocked(boolean clearMode) {
        AppleGsaAuthSession stale = activeSession;
        activeSession = null;
        BridgeCodecSupport.wipe(activeCompanionAnisetteUrlUtf8);
        activeCompanionAnisetteUrlUtf8 = null;
        if (clearMode) {
            activeAnisetteMode = null;
        }
        trustedDeviceChallengeSent = false;
        trustedPhones = List.of();
        return stale;
    }

    private AppleAccountAuthStatusCodec.Snapshot signingInSnapshotLocked(
            String mode, boolean companionConfigured) {
        return new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                revision,
                clampedNowMs(),
                AppleAccountAuthStatusCodec.AuthPhase.SIGNING_IN,
                false,
                null,
                mode,
                companionConfigured,
                false,
                false,
                false,
                false,
                List.of(),
                false,
                List.of(),
                null,
                null);
    }

    private AppleAccountAuthStatusCodec.Snapshot awaitingTwoFactorSnapshotLocked(
            String mode, boolean companionConfigured, String errorCode, Long serverErrorCode) {
        return twoFactorPhaseSnapshotLocked(
                AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                mode, companionConfigured, errorCode, serverErrorCode);
    }

    private AppleAccountAuthStatusCodec.Snapshot twoFactorPhaseSnapshotLocked(
            AppleAccountAuthStatusCodec.AuthPhase phase,
            String mode,
            boolean companionConfigured,
            String errorCode,
            Long serverErrorCode) {
        return new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                revision,
                clampedNowMs(),
                phase,
                false,
                null,
                mode,
                companionConfigured,
                false,
                false,
                false,
                false,
                List.of(),
                trustedDeviceChallengeSent,
                trustedPhones,
                errorCode,
                serverErrorCode);
    }

    private AppleAccountAuthStatusCodec.Snapshot withErrorSnapshotLocked(
            String mode, boolean companionConfigured, String errorCode, Long serverErrorCode) {
        return new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                revision,
                clampedNowMs(),
                AppleAccountAuthStatusCodec.AuthPhase.ERROR,
                false,
                null,
                mode,
                companionConfigured,
                false,
                false,
                false,
                false,
                List.of(),
                false,
                List.of(),
                errorCode,
                serverErrorCode);
    }

    static char[] decodeUtf8ToChars(byte[] utf8) throws IOException {
        if (utf8 == null || utf8.length == 0) {
            throw new IOException("Empty UTF-8 secret buffer");
        }
        char[] buf = new char[utf8.length];
        boolean returnBufDirectly = false;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            ByteBuffer in = ByteBuffer.wrap(utf8);
            CharBuffer out = CharBuffer.wrap(buf);
            CoderResult r1 = decoder.decode(in, out, true);
            if (!r1.isUnderflow()) {
                throw new IOException("Invalid UTF-8 sequence in secret input");
            }
            CoderResult r2 = decoder.flush(out);
            if (!r2.isUnderflow()) {
                throw new IOException("Truncated UTF-8 sequence in secret input");
            }
            int len = out.position();
            if (len == buf.length) {
                returnBufDirectly = true;
                return buf;
            }
            return Arrays.copyOf(buf, len);
        } finally {
            if (!returnBufDirectly) {
                Arrays.fill(buf, '\0');
            }
        }
    }

    private static URI parseAndValidateCompanionAnisetteUrl(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()
                || trimmed.length() > MAX_COMPANION_ANISETTE_URL_LEN
                || BridgeCodecSupport.hasControlChar(trimmed)) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException bad) {
            return null;
        }
        return AppleGsaHttpClient.isAllowedCompanionAnisetteUri(uri) ? uri : null;
    }

    private static boolean isSixAsciiDigits(byte[] codeUtf8) {
        if (codeUtf8 == null || codeUtf8.length != 6) {
            return false;
        }
        for (int i = 0; i < 6; i++) {
            int b = codeUtf8[i] & 0xFF;
            if (b < '0' || b > '9') {
                return false;
            }
        }
        return true;
    }

    private boolean isCurrentGeneration(long gen) {
        synchronized (stateLock) {
            return !closed && gen == sessionGeneration;
        }
    }

    /**
     * Publishes a sanitized status snapshot for a synchronously rejected auth command (used by
     * Desktop stdout IPC where commands do not have a synchronous RPC receipt channel).
     *
     * <p>Never clobbers an active in-flight {@code SIGNING_IN} or {@code VERIFYING_TWO_FACTOR}
     * operation (or {@code BUSY}/{@code CLOSED} rejections); preserves {@code AWAITING_TWO_FACTOR}
     * on 2FA-phase rejections while bumping {@code revision}; emits {@code ERROR} when in
     * {@code IDLE}/{@code SIGNED_IN}/{@code ERROR}.</p>
     */
    void publishRejectedCommandError(String errorCode) {
        if ("BUSY".equals(errorCode) || "CLOSED".equals(errorCode)) {
            return;
        }
        String safeCode = AppleAccountAuthStatusCodec.isValidErrorCode(errorCode)
                ? errorCode : "AUTH_FAILED";
        AppleAccountAuthStatusCodec.Snapshot next;
        synchronized (stateLock) {
            if (closed || opInFlight) {
                return;
            }
            AppleAccountAuthStatusCodec.AuthPhase curPhase = latestSnapshot.phase();
            if (curPhase == AppleAccountAuthStatusCodec.AuthPhase.SIGNING_IN
                    || curPhase == AppleAccountAuthStatusCodec.AuthPhase.VERIFYING_TWO_FACTOR) {
                return;
            }
            revision++;
            boolean companionConfigured = activeCompanionAnisetteUrlUtf8 != null;
            latestSnapshot = curPhase == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR
                    ? awaitingTwoFactorSnapshotLocked(activeAnisetteMode, companionConfigured, safeCode, null)
                    : withErrorSnapshotLocked(activeAnisetteMode, companionConfigured, safeCode, null);
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    private void publishAuthErrorIfCurrent(
            long gen, String errorCode, Long serverErrorCode, boolean destroyActiveSession) {
        String safeCode = AppleAccountAuthStatusCodec.isValidErrorCode(errorCode)
                ? errorCode : "AUTH_FAILED";
        AppleGsaAuthSession toDestroy = null;
        AppleAccountAuthStatusCodec.Snapshot errSnap;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            if (destroyActiveSession) {
                toDestroy = clearActiveSessionStateLocked(false);
            }
            revision++;
            latestSnapshot = withErrorSnapshotLocked(
                    activeAnisetteMode, activeCompanionAnisetteUrlUtf8 != null,
                    safeCode, serverErrorCode);
            errSnap = latestSnapshot;
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        notifyListener(errSnap);
    }

    private AppleAccountAuthStatusCodec.Snapshot snapshotFromVaultSummary(
            long rev, VaultSummary summary) {
        AppleAccountVaultCodec.SanitizedStatus st = summary.status();
        long ts = st.updatedAtEpochMs() > 0L
                ? BridgeCodecSupport.clampEpochMs(st.updatedAtEpochMs())
                : clampedNowMs();
        if (!st.signedIn()) {
            return new AppleAccountAuthStatusCodec.Snapshot(
                    AppleAccountAuthStatusCodec.VERSION,
                    rev,
                    ts,
                    AppleAccountAuthStatusCodec.AuthPhase.IDLE,
                    false,
                    null,
                    AppleAccountAuthStatusCodec.normalizeAnisetteModeOrNull(st.anisetteMode()),
                    summary.companionAnisetteConfigured(),
                    false,
                    false,
                    false,
                    false,
                    List.of(),
                    false,
                    List.of(),
                    null,
                    null);
        }
        return new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                rev,
                ts,
                AppleAccountAuthStatusCodec.AuthPhase.SIGNED_IN,
                true,
                AppleAccountAuthStatusCodec.normalizeAuthType(st.authType()),
                AppleAccountAuthStatusCodec.normalizeAnisetteModeOrNull(st.anisetteMode()),
                summary.companionAnisetteConfigured(),
                st.hasPet(),
                st.hasPlt(),
                st.hasIdmsData(),
                st.hasPassbookAuth(),
                st.serviceTokenNames(),
                false,
                List.of(),
                null,
                null);
    }

    private static AppleAccountAuthStatusCodec.Snapshot idleSnapshot(long rev, long nowMs) {
        return new AppleAccountAuthStatusCodec.Snapshot(
                AppleAccountAuthStatusCodec.VERSION,
                rev,
                nowMs,
                AppleAccountAuthStatusCodec.AuthPhase.IDLE,
                false,
                null,
                null,
                false,
                false,
                false,
                false,
                false,
                List.of(),
                false,
                List.of(),
                null,
                null);
    }

    private static List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> mapTrustedPhones(
            List<AppleGsaAuthSession.TrustedPhoneNumber> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<AppleAccountAuthStatusCodec.TrustedPhoneSummary> out = new ArrayList<>();
        for (AppleGsaAuthSession.TrustedPhoneNumber p : raw) {
            if (p == null || out.size() >= AppleAccountAuthStatusCodec.MAX_TRUSTED_PHONES) {
                continue;
            }
            if (p.obfuscatedNumber() == null || p.obfuscatedNumber().isEmpty()) {
                continue;
            }
            try {
                out.add(new AppleAccountAuthStatusCodec.TrustedPhoneSummary(
                        p.id(), p.obfuscatedNumber(), p.pushMode()));
            } catch (IllegalArgumentException ignored) {
                // Skip malformed entry safely.
            }
        }
        return List.copyOf(out);
    }

    private static String mapWatchMaterialError(IOException error) {
        return mapWatchErrorOrDefault(error, "WATCH_ANISETTE_UNAVAILABLE");
    }

    private static String mapWatchOrNetworkError(IOException error) {
        return mapWatchErrorOrDefault(error, "NETWORK_ERROR");
    }

    private static String mapSessionIoError(
            AppleGsaAuthSession.AnisetteMode mode, IOException error) {
        return mode == AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT
                ? mapWatchOrNetworkError(error)
                : "NETWORK_ERROR";
    }

    private static String mapWatchErrorOrDefault(IOException error, String fallback) {
        String msg = error.getMessage();
        if (msg == null) {
            return fallback;
        }
        return switch (msg) {
            case "WATCH_NOT_CONNECTED",
                    "WATCH_ANISETTE_UNAVAILABLE",
                    "ANISETTE_TIMEOUT",
                    "ANISETTE_FAILED",
                    "ANISETTE_BUSY",
                    "ANISETTE_MALFORMED",
                    "SESSION_RESET" -> msg;
            case "ANISETTE_SEND_FAILED",
                    "Watch Anisette source returned empty data",
                    "Watch Anisette source returned destroyed data" -> "ANISETTE_FAILED";
            default -> fallback;
        };
    }

    private long clampedNowMs() {
        return BridgeCodecSupport.clampEpochMs(wallClockMs.getAsLong());
    }

    private void notifyListener(AppleAccountAuthStatusCodec.Snapshot snap) {
        if (snap != null && statusListener != null) {
            try {
                statusListener.onStatusChanged(snap);
            } catch (RuntimeException ignored) {
                // Never allow listener exceptions to break coordinator state transitions.
            }
        }
    }

    private void logDiagnostic(
            String stage,
            String errorCode,
            Throwable error,
            Integer httpStatus,
            Long appleEc,
            String tokenName) {
        logDiagnostic(stage, errorCode, error, httpStatus, appleEc, tokenName, null, null, null);
    }

    private void logDiagnostic(
            String stage,
            String errorCode,
            Throwable error,
            Integer httpStatus,
            Long appleEc,
            String tokenName,
            AppleGsaAuthSession.AnisetteMode mode,
            AppleGsaAuthSession.DiagnosticPhase phase) {
        logDiagnostic(stage, errorCode, error, httpStatus, appleEc, tokenName, mode, phase, null);
    }

    private void logDiagnostic(
            String stage,
            String errorCode,
            Throwable error,
            Integer httpStatus,
            Long appleEc,
            String tokenName,
            AppleGsaAuthSession.AnisetteMode mode,
            AppleGsaAuthSession.DiagnosticPhase phase,
            String secondaryActionTag) {
        if (diagnosticLogger == null) {
            return;
        }
        String safeStage = sanitizeDiagToken(stage);
        String safeCode = sanitizeDiagToken(errorCode);
        Integer resolvedHttpStatus = httpStatus;
        Long resolvedAppleEc = appleEc;
        String endpoint = null;
        String causeName = null;
        String rootCauseName = null;
        String safeReason = null;
        if (error != null) {
            causeName = safeExceptionClassName(error);
            if (error instanceof AppleGsaHttpClient.HttpStatusException hse) {
                if (resolvedHttpStatus == null) {
                    resolvedHttpStatus = Integer.valueOf(hse.statusCode());
                }
                endpoint = hse.endpointTag();
            } else if (error instanceof AppleGsaAuthSession.AuthException ae) {
                if (resolvedHttpStatus == null) {
                    resolvedHttpStatus = ae.httpStatusCode();
                }
                if (resolvedAppleEc == null) {
                    resolvedAppleEc = ae.appleErrorCode();
                }
            }
            Throwable cur = error;
            for (int depth = 0; depth < 4; depth++) {
                Throwable next = cur.getCause();
                if (next == null || next == cur) {
                    break;
                }
                cur = next;
                if (cur instanceof AppleGsaHttpClient.HttpStatusException hse) {
                    if (resolvedHttpStatus == null) {
                        resolvedHttpStatus = Integer.valueOf(hse.statusCode());
                    }
                    if (endpoint == null) {
                        endpoint = hse.endpointTag();
                    }
                }
            }
            String leafName = safeExceptionClassName(cur);
            if (!leafName.equals(causeName)) {
                rootCauseName = leafName;
            }
            safeReason = classifySafeIoReason(error);
        }

        // Strictly zero-secret structured metadata: NEVER log error.getMessage(), URLs, emails,
        // passwords, 2FA codes, or token values.
        StringBuilder sb = new StringBuilder(160);
        sb.append("stage=").append(safeStage)
                .append(" error=").append(safeCode);
        if (mode != null) {
            sb.append(" mode=").append(mode.name());
        }
        if (phase != null) {
            sb.append(" phase=").append(phase.name());
        }
        if (causeName != null) {
            sb.append(" cause=").append(causeName);
        }
        if (rootCauseName != null) {
            sb.append(" rootCause=").append(rootCauseName);
        }
        if (safeReason != null) {
            sb.append(" reason=").append(safeReason);
        }
        if (endpoint != null && !endpoint.isEmpty()) {
            sb.append(" endpoint=").append(sanitizeDiagToken(endpoint));
        }
        if (resolvedHttpStatus != null) {
            sb.append(" httpStatus=").append(resolvedHttpStatus.intValue());
        }
        if (resolvedAppleEc != null) {
            sb.append(" appleEc=").append(resolvedAppleEc.longValue());
        }
        if (tokenName != null && !tokenName.isEmpty()) {
            sb.append(" token=").append(sanitizeDiagToken(tokenName));
        }
        String safeAuTag = allowlistedSecondaryActionTag(secondaryActionTag);
        if (safeAuTag != null) {
            sb.append(" au=").append(safeAuTag);
        }
        sb.append("; values logged=false.");
        try {
            diagnosticLogger.accept(sb.toString());
        } catch (RuntimeException ignored) {
            // Never allow diagnostic logger failures to affect auth state transitions.
        }
    }

    private void logTrustedDeviceChallenge(AppleGsaAuthSession session, int phoneCount) {
        if (diagnosticLogger == null) {
            return;
        }
        String msg = "stage=trustedDeviceChallenge"
                + " bodyKind=" + allowlistedTrustedChallengeKind(session.lastTrustedChallengeKind())
                + " buddyMlActive=" + session.hasBuddyMlChallenge()
                + " hasServerInfo=" + session.hasBuddyMlServerInfo()
                + " phones=" + Math.max(0, phoneCount)
                + "; values logged=false.";
        try {
            diagnosticLogger.accept(msg);
        } catch (RuntimeException ignored) {
            // Never allow diagnostic logger failures to affect auth state transitions.
        }
    }

    private void logPost2faSummary(String phase, AppleGsaAuthSession session) {
        if (diagnosticLogger == null) {
            return;
        }
        AppleAccountVaultCodec.SanitizedStatus st = session.sanitizedStatus();
        String msg = "stage=post2faSummary phase=" + sanitizeDiagToken(phase)
                + " masterUpgraded=" + session.lastMasterTokenUpgraded()
                + " cookieBinary=" + session.sessionCookieIsBinary()
                + " hasDsid=" + session.hasDsid()
                + " hasPet=" + st.hasPet()
                + " hasPlt=" + st.hasPlt()
                + " hasIdmsData=" + st.hasIdmsData()
                + " hasPassbook=" + st.hasPassbookAuth()
                + " hasStorefront=" + session.hasStorefront()
                + " submitMode=" + allowlistedSubmitMode(session.lastSubmitMode())
                + " akAction=" + AppleGsaProtocolSupport.normalizeAkAction(session.lastAkAction())
                + "; values logged=false.";
        try {
            diagnosticLogger.accept(msg);
        } catch (RuntimeException ignored) {
            // Never allow diagnostic logger failures to affect auth state transitions.
        }
    }

    private static String allowlistedTrustedChallengeKind(String kind) {
        if (kind == null) {
            return "none";
        }
        return switch (kind) {
            case "buddyMlPinView", "xmluiNoPinView", "json", "plist", "empty", "other", "none" -> kind;
            default -> "other";
        };
    }

    private static String allowlistedSubmitMode(String mode) {
        if (mode == null) {
            return "direct";
        }
        return switch (mode) {
            case "direct", "buddyMl", "validateCode", "smsJson" -> mode;
            default -> "direct";
        };
    }

    /**
     * Maps known OkHttp, JDK, plist/JSON parser, URI policy, and Anisette I/O failures to a
     * closed allowlist of compile-time constant diagnostic tokens. Never returns or copies any
     * part of {@code error.getMessage()}.
     */
    static String classifySafeIoReason(Throwable error) {
        if (error == null
                || error instanceof AppleGsaAuthSession.AuthException
                || error instanceof AppleGsaHttpClient.HttpStatusException) {
            return null;
        }
        IdentityHashMap<Throwable, Boolean> seen = new IdentityHashMap<>(6);
        Throwable cur = error;
        for (int depth = 0; depth <= 4 && cur != null; depth++) {
            if (seen.put(cur, Boolean.TRUE) != null) {
                break;
            }
            if (!(cur instanceof AppleGsaAuthSession.AuthException)
                    && !(cur instanceof AppleGsaHttpClient.HttpStatusException)) {
                String msg = cur.getMessage();
                if (msg != null && !msg.isEmpty()) {
                    if (isCanonicalWatchMaterialCode(msg)) {
                        return null;
                    }
                    String token = classifySafeIoMessage(msg);
                    if (token != null) {
                        return token;
                    }
                }
            }
            cur = cur.getCause();
        }
        return null;
    }

    private static boolean isCanonicalWatchMaterialCode(String msg) {
        return switch (msg) {
            case "WATCH_NOT_CONNECTED",
                    "WATCH_ANISETTE_UNAVAILABLE",
                    "ANISETTE_TIMEOUT",
                    "ANISETTE_FAILED",
                    "ANISETTE_BUSY",
                    "ANISETTE_MALFORMED",
                    "SESSION_RESET" -> true;
            default -> false;
        };
    }

    private static String classifySafeIoMessage(String msg) {
        // Watch Anisette send failure distinguished from Watch reply failure.
        if ("ANISETTE_SEND_FAILED".equals(msg)) {
            return "watch_anisette_send_failed";
        }

        // OkHttp / JDK transport error strings.
        if ("Canceled".equals(msg)) {
            return "canceled";
        }
        if (msg.startsWith("Connection reset")) {
            return "connection_reset";
        }
        if (msg.startsWith("Broken pipe")) {
            return "broken_pipe";
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        if (lower.startsWith("unexpected end of stream")) {
            return "unexpected_eof";
        }
        if (lower.startsWith("stream was reset:")) {
            return "http2_stream_reset";
        }
        if ("timeout".equals(lower)
                || "read timed out".equals(lower)
                || "connect timed out".equals(lower)) {
            return "timeout";
        }

        // BoundedXmlPlistParser messages.
        if ("Invalid plist size".equals(msg) || "Invalid XML plist size".equals(msg)) {
            return "plist_invalid_size";
        }
        if ("Expected non-empty <plist> root element".equals(msg)
                || "Expected non-empty <plist> or <dict> root element".equals(msg)) {
            return "plist_non_plist_root";
        }
        if ("Expected XML start tag".equals(msg)) {
            return "plist_not_xml";
        }
        if ("Unexpected EOF in XML plist".equals(msg)) {
            return "plist_unexpected_eof";
        }
        if ("Invalid binary plist".equals(msg)) {
            return "plist_invalid_binary";
        }
        if ("Buffer exceeds maximum byte limit".equals(msg)) {
            return "response_too_large";
        }
        if ("XML plist nesting limit exceeded".equals(msg)
                || "XML plist node limit exceeded".equals(msg)
                || "Binary plist nesting limit exceeded".equals(msg)) {
            return "plist_limit_exceeded";
        }
        if ("Empty XML start tag".equals(msg)
                || "Binary plist contains collection cycle".equals(msg)
                || "Non-finite plist real".equals(msg)
                || msg.startsWith("Unterminated XML")
                || msg.startsWith("Unterminated DOCTYPE")
                || msg.startsWith("Unterminated CDATA")
                || msg.startsWith("Unterminated closing tag </")
                || msg.startsWith("Missing closing tag </")
                || msg.startsWith("Mismatched closing tag </")
                || msg.startsWith("Expected closing tag </")
                || msg.startsWith("Expected <key> in plist")
                || msg.startsWith("Unsupported XML plist tag:")
                || msg.startsWith("Unexpected trailing content after </plist>")
                || msg.startsWith("Unexpected trailing content after </dict>")
                || msg.startsWith("Unexpected nested tag inside")
                || msg.startsWith("Internal DTD subset is not permitted")
                || msg.startsWith("Invalid plist ")) {
            return "plist_malformed";
        }

        // AppleGsaHttpClient / AppleGsaAuthSession URI policy, URL bag, JSON, and Anisette errors.
        if ("Blocked non-allowlisted Apple GSA URI".equals(msg)
                || "Blocked non-public GSA host".equals(msg)
                || "Invalid URL bag lookup URI".equals(msg)
                || "Invalid URL in GSA bag for critical key".equals(msg)
                || "Blocked non-Apple URL in GSA bag for critical key".equals(msg)) {
            return "uri_policy_blocked";
        }
        if ("Blocked non-public companion Anisette URI".equals(msg)
                || "Blocked companion Anisette URI".equals(msg)) {
            return "companion_uri_blocked";
        }
        if ("URL bag plist root is not a dictionary".equals(msg)
                || "URL bag plist is missing urls dictionary".equals(msg)) {
            return "url_bag_malformed";
        }
        if ("Invalid JSON response size".equals(msg)
                || "JSON response exceeds size bound".equals(msg)
                || "Invalid JSON response".equals(msg)) {
            return "json_invalid";
        }
        if ("Companion Anisette JSON root is not an object".equals(msg)
                || "Invalid companion Anisette client info".equals(msg)
                || "Missing or invalid companion Anisette field".equals(msg)
                || "Companion Anisette field exceeds size bound".equals(msg)
                || "Invalid optional companion Anisette field".equals(msg)
                || "Optional companion Anisette field exceeds size bound".equals(msg)
                || "Empty X-Apple-I-MD-RINFO".equals(msg)
                || "Invalid unsigned X-Apple-I-MD-RINFO".equals(msg)
                || "Invalid or imprecise numeric X-Apple-I-MD-RINFO".equals(msg)
                || "Missing X-Apple-I-MD-RINFO".equals(msg)) {
            return "companion_anisette_malformed";
        }
        if ("Failed to encode peer leaf certificate".equals(msg)) {
            return "leaf_cert_encode_failed";
        }
        if ("Watch Anisette source returned empty data".equals(msg)) {
            return "watch_anisette_empty";
        }
        if ("Watch Anisette source returned destroyed data".equals(msg)) {
            return "watch_anisette_destroyed";
        }
        if ("Companion Anisette source returned empty data".equals(msg)) {
            return "companion_anisette_empty";
        }
        return null;
    }

    static String allowlistedSecondaryActionTag(String tag) {
        if (tag == null) {
            return null;
        }
        return switch (tag) {
            case "trustedDeviceSecondaryAuth", "secondaryAuth", "other", "absent" -> tag;
            default -> null;
        };
    }

    private static String safeExceptionClassName(Throwable t) {
        if (t == null) {
            return "Unknown";
        }
        String simple = t.getClass().getSimpleName();
        if (simple == null || simple.isEmpty()) {
            Class<?> sup = t.getClass().getSuperclass();
            simple = sup != null ? sup.getSimpleName() : "Throwable";
        }
        return sanitizeDiagToken(simple);
    }

    private static String sanitizeDiagToken(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "unknown";
        }
        int len = Math.min(raw.length(), 64);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "unknown" : sb.toString();
    }
}
