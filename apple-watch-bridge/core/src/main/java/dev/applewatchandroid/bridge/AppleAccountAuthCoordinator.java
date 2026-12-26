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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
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

    private final VaultBackend vault;
    private final WatchMaterialProvider watchMaterialProvider;
    private final StatusListener statusListener;
    private final AppleGsaHttpClient.HttpTransport httpTransport;
    private final LongSupplier wallClockMs;
    private final SecureRandom random;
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
                new SecureRandom());
    }

    AppleAccountAuthCoordinator(
            VaultBackend vault,
            WatchMaterialProvider watchMaterialProvider,
            StatusListener statusListener,
            AppleGsaHttpClient.HttpTransport httpTransport,
            LongSupplier wallClockMs,
            SecureRandom random) {
        this.vault = Objects.requireNonNull(vault, "VaultBackend is required");
        this.watchMaterialProvider = Objects.requireNonNull(
                watchMaterialProvider, "WatchMaterialProvider is required");
        this.statusListener = statusListener;
        this.httpTransport = httpTransport == null ? AppleGsaHttpClient.defaultTransport() : httpTransport;
        this.wallClockMs = wallClockMs == null ? System::currentTimeMillis : wallClockMs;
        this.random = random == null ? new SecureRandom() : random;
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
        }
        AppleAccountAuthStatusCodec.Snapshot next = null;
        synchronized (stateLock) {
            if (closed || expectedGen != sessionGeneration || opInFlight || activeSession != null) {
                return;
            }
            revision++;
            if (loadFailed) {
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.ERROR,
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
                        "VAULT_UNAVAILABLE",
                        null);
            } else {
                latestSnapshot = snapshotFromVaultSummary(revision, summary);
            }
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
                staleSession = activeSession;
                activeSession = null;
                wipe(activeCompanionAnisetteUrlUtf8);
                activeCompanionAnisetteUrlUtf8 = companionUrlCopy == null ? null : companionUrlCopy.clone();
                activeAnisetteMode = canonicalMode;
                trustedDeviceChallengeSent = false;
                trustedPhones = List.of();
                opInFlight = true;
                revision++;
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.SIGNING_IN,
                        false,
                        null,
                        canonicalMode,
                        companionUrlCopy != null,
                        false,
                        false,
                        false,
                        false,
                        List.of(),
                        false,
                        List.of(),
                        null,
                        null);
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
                        wipe(activeCompanionAnisetteUrlUtf8);
                        activeCompanionAnisetteUrlUtf8 = null;
                    }
                }
                return CommandReceipt.rejected("CLOSED");
            }
        } finally {
            if (!handedOff) {
                wipe(appleIdCopy);
                wipe(passwordCopy);
                wipe(companionUrlCopy);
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
        WatchAccountsInfoCodec.WatchAkDevice watchDevice = null;
        AppleGsaAuthSession.Config config = null;
        AppleGsaAuthSession session = null;
        boolean sessionKeptFor2fa = false;
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            appleIdChars = decodeUtf8ToChars(appleIdUtf8);
            passwordChars = decodeUtf8ToChars(passwordUtf8);
            wipe(appleIdUtf8);
            wipe(passwordUtf8);

            // Best-effort preserve localDeviceUuidUtf8 from an existing vault; corrupt vault
            // must never prevent a clean recovery sign-in.
            try (AppleAccountVaultCodec.VaultRecord existing = vault.load()) {
                if (existing != null) {
                    localDeviceUuidUtf8 = existing.localDeviceUuidUtf8();
                }
            } catch (Exception ignored) {
                localDeviceUuidUtf8 = null;
            }
            if (localDeviceUuidUtf8 == null || localDeviceUuidUtf8.length == 0) {
                localDeviceUuidUtf8 = UUID.randomUUID().toString()
                        .toUpperCase(Locale.ROOT)
                        .getBytes(StandardCharsets.US_ASCII);
            }
            if (!isCurrentGeneration(gen)) {
                return;
            }

            AppleGsaAuthSession.AnisetteSource watchAnisetteSource;
            AppleGsaAuthSession.AnisetteSource companionAnisetteSource;
            if (mode == AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT) {
                try {
                    watchDevice = watchMaterialProvider.fetchWatchAkDevice(WATCH_MATERIAL_TIMEOUT_MS);
                } catch (IOException watchError) {
                    publishAuthErrorIfCurrent(gen, mapWatchMaterialError(watchError), null, true);
                    return;
                }
                watchAnisetteSource = () -> watchMaterialProvider.fetchFreshWatchAnisette(WATCH_MATERIAL_TIMEOUT_MS);
                companionAnisetteSource = null;
            } else {
                companionAnisetteSource = () -> {
                    try (AppleGsaHttpClient.CompanionAnisetteSnapshot snap =
                                 AppleGsaHttpClient.fetchCompanionAnisette(companionUri, httpTransport)) {
                        return snap.copyAnisetteData();
                    }
                };
                if (watchMaterialProvider.isWatchConnected()) {
                    try {
                        watchDevice = watchMaterialProvider.fetchWatchAkDevice(
                                WATCH_PROXIED_BEST_EFFORT_TIMEOUT_MS);
                    } catch (IOException ignored) {
                        watchDevice = null;
                    }
                }
                // Mid-2FA Watch disconnect must NEVER abort COMPANION_PROXIED sign-in.
                watchAnisetteSource = watchDevice == null
                        ? null
                        : () -> {
                            try {
                                return watchMaterialProvider.fetchFreshWatchAnisette(
                                        WATCH_PROXIED_BEST_EFFORT_TIMEOUT_MS);
                            } catch (IOException ignored) {
                                return null;
                            }
                        };
            }
            if (!isCurrentGeneration(gen)) {
                return;
            }

            config = new AppleGsaAuthSession.Config(
                    mode,
                    watchAnisetteSource,
                    companionAnisetteSource,
                    watchDevice,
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
            wipeChars(appleIdChars);
            appleIdChars = null;
            wipeChars(passwordChars);
            passwordChars = null;

            if (!isCurrentGeneration(gen)) {
                return;
            }

            if (outcome instanceof AppleGsaAuthSession.AuthOutcome.TwoFactorRequired) {
                sessionKeptFor2fa = true;
                AppleAccountAuthStatusCodec.Snapshot awaitingInitial = null;
                synchronized (stateLock) {
                    if (closed || gen != sessionGeneration) {
                        return;
                    }
                    trustedDeviceChallengeSent = false;
                    trustedPhones = List.of();
                    revision++;
                    latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                            AppleAccountAuthStatusCodec.VERSION,
                            revision,
                            clampedNowMs(),
                            AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                            false,
                            null,
                            canonicalMode,
                            companionUrlUtf8 != null,
                            false,
                            false,
                            false,
                            false,
                            List.of(),
                            false,
                            List.of(),
                            null,
                            null);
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
                } catch (IOException | RuntimeException ignored) {
                    // User can still submit code or manually retry trigger/SMS.
                }
                AppleAccountAuthStatusCodec.Snapshot awaitingUpdated = null;
                synchronized (stateLock) {
                    if (closed || gen != sessionGeneration) {
                        return;
                    }
                    opInFlight = false;
                    trustedDeviceChallengeSent = challengeSent;
                    trustedPhones = mappedPhones;
                    revision++;
                    latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                            AppleAccountAuthStatusCodec.VERSION,
                            revision,
                            clampedNowMs(),
                            AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                            false,
                            null,
                            canonicalMode,
                            companionUrlUtf8 != null,
                            false,
                            false,
                            false,
                            false,
                            List.of(),
                            trustedDeviceChallengeSent,
                            trustedPhones,
                            null,
                            null);
                    awaitingUpdated = latestSnapshot;
                }
                notifyListener(awaitingUpdated);
                return;
            }

            if (outcome instanceof AppleGsaAuthSession.AuthOutcome.Authenticated) {
                finalizeAuthenticatedSession(gen, session, companionUrlUtf8);
            }
        } catch (AppleGsaAuthSession.AuthException authError) {
            publishAuthErrorIfCurrent(
                    gen,
                    authError.errorCode().name(),
                    authError.appleErrorCode(),
                    true);
        } catch (IOException ioError) {
            String errCode = mode == AppleGsaAuthSession.AnisetteMode.WATCH_DIRECT
                    ? mapWatchOrNetworkError(ioError)
                    : "NETWORK_ERROR";
            publishAuthErrorIfCurrent(gen, errCode, null, true);
        } catch (Exception unexpected) {
            publishAuthErrorIfCurrent(gen, "AUTH_FAILED", null, true);
        } finally {
            wipe(appleIdUtf8);
            wipe(passwordUtf8);
            wipe(companionUrlUtf8);
            wipeChars(appleIdChars);
            wipeChars(passwordChars);
            wipe(localDeviceUuidUtf8);
            if (watchDevice != null) {
                watchDevice.destroy();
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

    CommandReceipt triggerTwoFactorChallenge() {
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
            executor.execute(() -> runTriggerTwoFactor(gen, session));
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
        } catch (AppleGsaAuthSession.AuthException authError) {
            errorCode = authError.errorCode().name();
            serverErrorCode = authError.appleErrorCode();
        } catch (IOException ioError) {
            errorCode = "NETWORK_ERROR";
        } catch (Exception unexpected) {
            errorCode = "TWO_FACTOR_CHALLENGE_FAILED";
        }
        AppleAccountAuthStatusCodec.Snapshot next = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            if (sent) {
                trustedDeviceChallengeSent = true;
                if (phones != null) {
                    trustedPhones = phones;
                }
            }
            revision++;
            latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                    AppleAccountAuthStatusCodec.VERSION,
                    revision,
                    clampedNowMs(),
                    AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                    false,
                    null,
                    activeAnisetteMode,
                    activeCompanionAnisetteUrlUtf8 != null,
                    false,
                    false,
                    false,
                    false,
                    List.of(),
                    trustedDeviceChallengeSent,
                    trustedPhones,
                    errorCode,
                    serverErrorCode);
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    CommandReceipt submitTwoFactorCode(byte[] codeUtf8) {
        return submitSecondFactorCodeInternal(false, -1, codeUtf8);
    }

    CommandReceipt requestSmsCode(int phoneId) {
        if (phoneId < 0) {
            return CommandReceipt.rejected("INVALID_PHONE_ID");
        }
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
            executor.execute(() -> runRequestSmsCode(gen, session, phoneId));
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
        } catch (IOException ioError) {
            errorCode = "NETWORK_ERROR";
        } catch (Exception unexpected) {
            errorCode = "SMS_REQUEST_FAILED";
        }
        AppleAccountAuthStatusCodec.Snapshot next = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            revision++;
            latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                    AppleAccountAuthStatusCodec.VERSION,
                    revision,
                    clampedNowMs(),
                    AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                    false,
                    null,
                    activeAnisetteMode,
                    activeCompanionAnisetteUrlUtf8 != null,
                    false,
                    false,
                    false,
                    false,
                    List.of(),
                    trustedDeviceChallengeSent,
                    trustedPhones,
                    errorCode,
                    serverErrorCode);
            next = latestSnapshot;
        }
        notifyListener(next);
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
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.VERIFYING_TWO_FACTOR,
                        false,
                        null,
                        activeAnisetteMode,
                        companionUrlCopy != null,
                        false,
                        false,
                        false,
                        false,
                        List.of(),
                        trustedDeviceChallengeSent,
                        trustedPhones,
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
                wipe(codeCopy);
                wipe(companionUrlCopy);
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
        try {
            if (!isCurrentGeneration(gen)) {
                return;
            }
            codeChars = decodeUtf8ToChars(codeUtf8);
            wipe(codeUtf8);
            if (smsMode) {
                session.submitSmsCode(phoneId, codeChars);
            } else {
                session.submitTrustedDeviceCode(codeChars);
            }
            wipeChars(codeChars);
            codeChars = null;
            if (!isCurrentGeneration(gen)) {
                return;
            }
            finalizeAuthenticatedSession(gen, session, companionUrlUtf8);
        } catch (AppleGsaAuthSession.AuthException authError) {
            boolean retryableCode =
                    authError.errorCode() == AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE
                            || Long.valueOf(-21669L).equals(authError.appleErrorCode())
                            || authError.errorCode() == AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF;
            if (retryableCode) {
                AppleAccountAuthStatusCodec.Snapshot retrySnap = null;
                synchronized (stateLock) {
                    if (closed || gen != sessionGeneration) {
                        return;
                    }
                    opInFlight = false;
                    revision++;
                    latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                            AppleAccountAuthStatusCodec.VERSION,
                            revision,
                            clampedNowMs(),
                            AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                            false,
                            null,
                            activeAnisetteMode,
                            activeCompanionAnisetteUrlUtf8 != null,
                            false,
                            false,
                            false,
                            false,
                            List.of(),
                            trustedDeviceChallengeSent,
                            trustedPhones,
                            authError.errorCode().name(),
                            authError.appleErrorCode());
                    retrySnap = latestSnapshot;
                }
                notifyListener(retrySnap);
            } else {
                publishAuthErrorIfCurrent(
                        gen, authError.errorCode().name(), authError.appleErrorCode(), true);
            }
        } catch (IOException ioError) {
            publishAuthErrorIfCurrent(gen, "NETWORK_ERROR", null, true);
        } catch (Exception unexpected) {
            publishAuthErrorIfCurrent(gen, "TWO_FACTOR_VERIFY_FAILED", null, true);
        } finally {
            wipe(codeUtf8);
            wipe(companionUrlUtf8);
            wipeChars(codeChars);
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
        // Best-effort isolated per-token minting when session keys permit apptokens.
        if (session.hasAppTokensSessionKeys()) {
            AppleAccountVaultCodec.SanitizedStatus cur = session.sanitizedStatus();
            String[] wanted = new String[]{
                    AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH,
                    AppleAccountVaultCodec.TOKEN_PET,
                    AppleAccountVaultCodec.TOKEN_PLT,
                    AppleAccountVaultCodec.TOKEN_IDMSDATA
            };
            boolean[] present = new boolean[]{
                    cur.hasPassbookAuth(),
                    cur.hasPet(),
                    cur.hasPlt(),
                    cur.hasIdmsData()
            };
            for (int i = 0; i < wanted.length; i++) {
                if (present[i]) {
                    continue;
                }
                if (!isCurrentGeneration(gen)) {
                    return;
                }
                try {
                    session.fetchAppTokens(List.of(wanted[i]));
                } catch (IOException | RuntimeException ignored) {
                    // Isolated per-token: one rejected appId never blocks other tokens or vault save.
                }
            }
        }
        if (!isCurrentGeneration(gen)) {
            return;
        }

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
            publishAuthErrorIfCurrent(gen, "VAULT_SAVE_FAILED", null, true);
            return;
        }

        AppleGsaAuthSession toDestroy = null;
        AppleAccountAuthStatusCodec.Snapshot signedInSnap = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                toDestroy = session;
            } else {
                toDestroy = activeSession;
                activeSession = null;
                wipe(activeCompanionAnisetteUrlUtf8);
                activeCompanionAnisetteUrlUtf8 = null;
                activeAnisetteMode = null;
                trustedDeviceChallengeSent = false;
                trustedPhones = List.of();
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
            toDestroy = activeSession;
            activeSession = null;
            wipe(activeCompanionAnisetteUrlUtf8);
            activeCompanionAnisetteUrlUtf8 = null;
            activeAnisetteMode = null;
            trustedDeviceChallengeSent = false;
            trustedPhones = List.of();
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
            toDestroy = activeSession;
            activeSession = null;
            wipe(activeCompanionAnisetteUrlUtf8);
            activeCompanionAnisetteUrlUtf8 = null;
            activeAnisetteMode = null;
            trustedDeviceChallengeSent = false;
            trustedPhones = List.of();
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
                } catch (RuntimeException ignored) {
                    // Unconditionally proceed to vault clear even if hook fails.
                }
            }
        } finally {
            try {
                vault.clear();
            } catch (Exception failure) {
                clearError = "VAULT_CLEAR_FAILED";
            } finally {
                if (afterVaultClearHook != null) {
                    try {
                        afterVaultClearHook.run();
                    } catch (RuntimeException ignored) {
                        // Never suppress status publication if post-clear hook fails.
                    }
                }
            }
        }
        AppleAccountAuthStatusCodec.Snapshot next = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            revision++;
            if (clearError == null) {
                latestSnapshot = idleSnapshot(revision, clampedNowMs());
            } else {
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.ERROR,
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
                        clearError,
                        null);
            }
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
            toDestroy = activeSession;
            activeSession = null;
            wipe(activeCompanionAnisetteUrlUtf8);
            activeCompanionAnisetteUrlUtf8 = null;
            activeAnisetteMode = null;
            trustedDeviceChallengeSent = false;
            trustedPhones = List.of();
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
            toDestroy = activeSession;
            activeSession = null;
            wipe(activeCompanionAnisetteUrlUtf8);
            activeCompanionAnisetteUrlUtf8 = null;
            activeAnisetteMode = null;
            trustedDeviceChallengeSent = false;
            trustedPhones = List.of();
        }
        if (toDestroy != null) {
            toDestroy.destroy();
        }
        executor.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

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
        AppleAccountAuthStatusCodec.Snapshot next = null;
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
            if (curPhase == AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR) {
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.AWAITING_TWO_FACTOR,
                        false,
                        null,
                        activeAnisetteMode,
                        activeCompanionAnisetteUrlUtf8 != null,
                        false,
                        false,
                        false,
                        false,
                        List.of(),
                        trustedDeviceChallengeSent,
                        trustedPhones,
                        safeCode,
                        null);
            } else {
                latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                        AppleAccountAuthStatusCodec.VERSION,
                        revision,
                        clampedNowMs(),
                        AppleAccountAuthStatusCodec.AuthPhase.ERROR,
                        false,
                        null,
                        activeAnisetteMode,
                        activeCompanionAnisetteUrlUtf8 != null,
                        false,
                        false,
                        false,
                        false,
                        List.of(),
                        false,
                        List.of(),
                        safeCode,
                        null);
            }
            next = latestSnapshot;
        }
        notifyListener(next);
    }

    private void publishAuthErrorIfCurrent(
            long gen, String errorCode, Long serverErrorCode, boolean destroyActiveSession) {
        String safeCode = AppleAccountAuthStatusCodec.isValidErrorCode(errorCode)
                ? errorCode : "AUTH_FAILED";
        AppleGsaAuthSession toDestroy = null;
        AppleAccountAuthStatusCodec.Snapshot errSnap = null;
        synchronized (stateLock) {
            if (closed || gen != sessionGeneration) {
                return;
            }
            opInFlight = false;
            if (destroyActiveSession) {
                toDestroy = activeSession;
                activeSession = null;
                wipe(activeCompanionAnisetteUrlUtf8);
                activeCompanionAnisetteUrlUtf8 = null;
                trustedDeviceChallengeSent = false;
                trustedPhones = List.of();
            }
            revision++;
            latestSnapshot = new AppleAccountAuthStatusCodec.Snapshot(
                    AppleAccountAuthStatusCodec.VERSION,
                    revision,
                    clampedNowMs(),
                    AppleAccountAuthStatusCodec.AuthPhase.ERROR,
                    false,
                    null,
                    activeAnisetteMode,
                    activeCompanionAnisetteUrlUtf8 != null,
                    false,
                    false,
                    false,
                    false,
                    List.of(),
                    false,
                    List.of(),
                    safeCode,
                    serverErrorCode);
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
        String msg = error.getMessage();
        if (msg != null && ("WATCH_NOT_CONNECTED".equals(msg)
                || "ANISETTE_TIMEOUT".equals(msg)
                || "ANISETTE_FAILED".equals(msg)
                || "ANISETTE_BUSY".equals(msg)
                || "ANISETTE_MALFORMED".equals(msg)
                || "SESSION_RESET".equals(msg))) {
            return msg;
        }
        return "WATCH_ANISETTE_UNAVAILABLE";
    }

    private static String mapWatchOrNetworkError(IOException error) {
        String msg = error.getMessage();
        if (msg != null && ("WATCH_NOT_CONNECTED".equals(msg)
                || "ANISETTE_TIMEOUT".equals(msg)
                || "ANISETTE_FAILED".equals(msg)
                || "ANISETTE_BUSY".equals(msg)
                || "ANISETTE_MALFORMED".equals(msg)
                || "SESSION_RESET".equals(msg))) {
            return msg;
        }
        return "NETWORK_ERROR";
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

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static void wipeChars(char[] chars) {
        if (chars != null) {
            Arrays.fill(chars, '\0');
        }
    }
}
