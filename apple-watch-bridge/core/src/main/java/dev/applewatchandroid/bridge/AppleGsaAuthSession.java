package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.LongSupplier;

/**
 * Apple Grand Slam Auth (GSA) SRP-6a + HSA2 2FA + {@code o="apptokens"} session state machine.
 *
 * <p>Implements binary-verified iOS 26.2 ({@code AppleIDAuthSupport}, {@code AuthKit}, {@code akd},
 * {@code AAAFoundation}) headers, {@code cpd} client-provided data, Neg1/Neg2 cookie type
 * preservation, TLS channel binding ({@code sc}), status retry/error ordering, Trusted Device and
 * SMS HSA2 second-factor flows, direct post-2FA HTTP response header token harvesting, and
 * {@code o="apptokens"} minting. Pure protocol/header builders live in
 * {@link AppleGsaProtocolSupport}; off-lock response harvesting lives in
 * {@link AppleGsaResponseHarvester}. Zero secrets or PII appear in logs, exceptions, or
 * {@code toString()}. Strictly Android API 33 compatible.</p>
 */
final class AppleGsaAuthSession implements AutoCloseable {
    static final String DEFAULT_COMPANION_CLIENT_INFO =
            "<iPhone17,2> <iPhone OS;26.2;23C54> <com.apple.AuthKit/1 (com.apple.Preferences/1)>";
    static final String DEFAULT_LOCALE = "en_US";
    static final String DEFAULT_TIME_ZONE = "UTC";

    private static final List<String> OFFERED_PROTOCOLS = List.of(
            AppleGsaSrpClient.PROTOCOL_S2K,
            AppleGsaSrpClient.PROTOCOL_S2K_FO);
    private static final int MAX_APP_IDS_PER_REQUEST = 32;

    enum AnisetteMode {
        WATCH_DIRECT,
        COMPANION_PROXIED
    }

    enum DiagnosticPhase {
        IDLE,
        URL_BAG,
        WATCH_ANISETTE,
        COMPANION_ANISETTE,
        SRP_INIT_HTTP,
        SRP_INIT_PARSE,
        SRP_COMPLETE_HTTP,
        SRP_COMPLETE_PARSE,
        SPD_DECRYPT,
        APP_TOKENS_HTTP,
        APP_TOKENS_PARSE,
        TWO_FACTOR_TRIGGER,
        TWO_FACTOR_SUBMIT,
        SMS_REQUEST,
        SMS_SUBMIT
    }

    enum State {
        IDLE,
        AWAITING_SECOND_FACTOR,
        AUTHENTICATED,
        CLOSED
    }

    enum AuthErrorCode {
        INVALID_CREDENTIALS,
        INVALID_MASTER_TOKEN,
        INVALID_SECOND_FACTOR_CODE,
        ANISETTE_REPROVISIONING_REQUIRED,
        ANISETTE_RESYNC_REQUIRED,
        SERVER_BACKOFF,
        SERVER_ERROR,
        PROTOCOL_ERROR
    }

    static final class AuthException extends IOException {
        private final AuthErrorCode errorCode;
        private final Long appleErrorCode;
        private final Long appleSubErrorCode;
        private final Integer httpStatusCode;

        AuthException(
                AuthErrorCode errorCode,
                Long appleErrorCode,
                Long appleSubErrorCode,
                Integer httpStatusCode,
                String safeMessage) {
            super(safeMessage);
            this.errorCode = errorCode;
            this.appleErrorCode = appleErrorCode;
            this.appleSubErrorCode = appleSubErrorCode;
            this.httpStatusCode = httpStatusCode;
        }

        AuthException(AuthErrorCode errorCode, String safeMessage, Throwable cause) {
            super(safeMessage, cause);
            this.errorCode = errorCode;
            this.appleErrorCode = null;
            this.appleSubErrorCode = null;
            this.httpStatusCode = null;
        }

        AuthErrorCode errorCode() { return errorCode; }
        Long appleErrorCode() { return appleErrorCode; }
        Long appleSubErrorCode() { return appleSubErrorCode; }
        Integer httpStatusCode() { return httpStatusCode; }
    }

    record TrustedPhoneNumber(int id, String obfuscatedNumber, String pushMode) {
        TrustedPhoneNumber {
            if (id < 0) {
                throw new IllegalArgumentException("Invalid trusted phone number id");
            }
            obfuscatedNumber = AppleGsaResponseHarvester.sanitizeDisplayText(obfuscatedNumber, 64);
            pushMode = AppleGsaResponseHarvester.sanitizeTokenLabel(pushMode, 32);
        }
    }

    sealed interface AuthOutcome {
        record Authenticated(AppleAccountVaultCodec.SanitizedStatus status) implements AuthOutcome { }
        record TwoFactorRequired(String secondaryActionBagKey) implements AuthOutcome { }
    }

    @FunctionalInterface
    interface AnisetteSource {
        WatchAnisetteCodec.AnisetteData fetchFresh() throws IOException;
    }

    static final class Config implements AutoCloseable {
        private final AnisetteMode anisetteMode;
        private final AnisetteSource watchAnisetteSource;
        private final AnisetteSource companionAnisetteSource;
        private final WatchAccountsInfoCodec.WatchAkDevice watchDevice;
        private final byte[] localDeviceUuidUtf8;
        private final String companionClientInfo;
        private final String locale;
        private final String timeZone;
        private final boolean disregardChannelBindings;
        private final LongSupplier wallClockMs;
        private final SecureRandom random;
        private final AppleGsaHttpClient.HttpTransport transport;
        private boolean destroyed;

        Config(
                AnisetteMode anisetteMode,
                AnisetteSource watchAnisetteSource,
                AnisetteSource companionAnisetteSource,
                WatchAccountsInfoCodec.WatchAkDevice watchDevice,
                byte[] localDeviceUuidUtf8,
                String companionClientInfo,
                String locale,
                String timeZone,
                boolean disregardChannelBindings,
                LongSupplier wallClockMs,
                SecureRandom random,
                AppleGsaHttpClient.HttpTransport transport) {
            AnisetteMode resolvedMode = anisetteMode == null ? AnisetteMode.WATCH_DIRECT : anisetteMode;
            if (resolvedMode == AnisetteMode.WATCH_DIRECT && watchAnisetteSource == null) {
                throw new IllegalArgumentException("watchAnisetteSource is required in WATCH_DIRECT mode");
            }
            if (resolvedMode == AnisetteMode.COMPANION_PROXIED && companionAnisetteSource == null) {
                throw new IllegalArgumentException("companionAnisetteSource is required in COMPANION_PROXIED mode");
            }
            if (localDeviceUuidUtf8 == null
                    || localDeviceUuidUtf8.length == 0
                    || localDeviceUuidUtf8.length > 128
                    || !AppleGsaResponseHarvester.isPrintableAsciiHeaderBytes(localDeviceUuidUtf8)) {
                throw new IllegalArgumentException("localDeviceUuidUtf8 must be non-empty printable ASCII");
            }
            if (watchDevice != null) {
                if (watchDevice.isDestroyed()) {
                    throw new IllegalArgumentException("watchDevice is destroyed");
                }
                validateWatchDeviceHeaderFields(watchDevice);
            }
            String safeClientInfo = AppleGsaResponseHarvester.sanitizeHeaderText(
                    companionClientInfo == null || companionClientInfo.isEmpty()
                            ? DEFAULT_COMPANION_CLIENT_INFO
                            : companionClientInfo,
                    512);
            String safeLocale = AppleGsaResponseHarvester.sanitizeHeaderText(
                    locale == null || locale.isEmpty() ? DEFAULT_LOCALE : locale, 64);
            String safeTimeZone = AppleGsaResponseHarvester.sanitizeHeaderText(
                    timeZone == null || timeZone.isEmpty() ? DEFAULT_TIME_ZONE : timeZone, 64);

            WatchAccountsInfoCodec.WatchAkDevice watchCopy = null;
            byte[] uuidCopy = null;
            boolean ok = false;
            try {
                watchCopy = watchDevice == null ? null : watchDevice.copy();
                uuidCopy = localDeviceUuidUtf8.clone();
                ok = true;
            } finally {
                if (!ok) {
                    if (watchCopy != null) {
                        watchCopy.destroy();
                    }
                    BridgeCodecSupport.wipe(uuidCopy);
                }
            }

            this.anisetteMode = resolvedMode;
            this.watchAnisetteSource = watchAnisetteSource;
            this.companionAnisetteSource = companionAnisetteSource;
            this.watchDevice = watchCopy;
            this.localDeviceUuidUtf8 = uuidCopy;
            this.companionClientInfo = safeClientInfo;
            this.locale = safeLocale;
            this.timeZone = safeTimeZone;
            this.disregardChannelBindings = disregardChannelBindings;
            this.wallClockMs = wallClockMs == null ? System::currentTimeMillis : wallClockMs;
            this.random = random == null ? new SecureRandom() : random;
            this.transport = transport == null ? AppleGsaHttpClient.defaultTransport() : transport;
        }

        synchronized boolean isDestroyed() {
            return destroyed;
        }

        synchronized void destroy() {
            destroyed = true;
            BridgeCodecSupport.wipe(localDeviceUuidUtf8);
            if (watchDevice != null) {
                watchDevice.destroy();
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "AppleGsaAuthSession.Config[mode=" + anisetteMode
                    + ", hasWatchDevice=" + (watchDevice != null)
                    + ", disregardChannelBindings=" + disregardChannelBindings + "]";
        }

        private static void validateWatchDeviceHeaderFields(WatchAccountsInfoCodec.WatchAkDevice device) {
            byte[] clientInfo = device.serverFriendlyDescriptionUtf8();
            byte[] deviceId = device.uniqueDeviceIdentifierUtf8();
            try {
                if (clientInfo != null && clientInfo.length > 0
                        && !AppleGsaResponseHarvester.isPrintableAsciiHeaderBytes(clientInfo)) {
                    throw new IllegalArgumentException(
                            "watchDevice serverFriendlyDescription contains invalid HTTP header bytes");
                }
                if (deviceId != null && deviceId.length > 0
                        && !AppleGsaResponseHarvester.isPrintableAsciiHeaderBytes(deviceId)) {
                    throw new IllegalArgumentException(
                            "watchDevice uniqueDeviceIdentifier contains invalid HTTP header bytes");
                }
            } finally {
                BridgeCodecSupport.wipe(clientInfo);
                BridgeCodecSupport.wipe(deviceId);
            }
        }
    }

    private final Object stateLock = new Object();
    private final AnisetteMode anisetteMode;
    private final AnisetteSource watchAnisetteSource;
    private final AnisetteSource companionAnisetteSource;
    private final WatchAccountsInfoCodec.WatchAkDevice watchDevice;
    private final byte[] localDeviceUuidUtf8;
    private final byte[] localUserUuidHashUpperHexUtf8;
    private final String companionClientInfo;
    private final String locale;
    private final String timeZone;
    private final boolean disregardChannelBindings;
    private final LongSupplier wallClockMs;
    private final SecureRandom random;
    private final AppleGsaHttpClient.HttpTransport transport;

    private State state = State.IDLE;
    private volatile DiagnosticPhase lastPhase = DiagnosticPhase.IDLE;
    private boolean operationInFlight;
    private AppleGsaHttpClient.UrlBag urlBag;
    private long serverClockOffsetMs;
    private String secondaryActionBagKey;
    private String secondaryActionDiagTag;
    private String authType;
    private long updatedAtEpochMs;
    private boolean sessionCookieIsString;
    private volatile boolean lastMasterTokenUpgraded;
    private AppleGsaBuddyMlParser.PinViewChallenge activeBuddyMlChallenge;
    private volatile String lastTrustedChallengeKind = "none";
    private volatile String lastSubmitMode = "direct";
    private volatile String lastAkAction = "none";

    private byte[] appleIdUtf8;
    private byte[] altDsidUtf8;
    private byte[] dsidUtf8;
    private byte[] gsIdmsTokenUtf8;
    private byte[] sessionKeySk;
    private byte[] encryptedSessionKey;
    private byte[] sessionCookieC;
    private byte[] petTokenUtf8;
    private byte[] hbTokenUtf8;
    private byte[] shortLivedTokenUtf8;
    private byte[] continuationKeyUtf8;
    private byte[] passwordResetKeyUtf8;
    private byte[] idmsDataUtf8;
    private byte[] storefrontUtf8;

    private final Map<String, AppleAccountVaultCodec.TokenEntry> serviceTokens = new LinkedHashMap<>();
    private final Map<String, AppleGsaResponseHarvester.ContinuationHeader> continuationHeaders =
            new LinkedHashMap<>();

    /**
     * Immutable-in-flight wipeable snapshot of session inputs taken under {@code stateLock} before
     * any unlocked network or Anisette I/O.
     */
    private static final class RequestSnapshot implements AutoCloseable {
        final byte[] localDeviceUuidUtf8;
        final byte[] localUserUuidHashUpperHexUtf8;
        final WatchAccountsInfoCodec.WatchAkDevice watchDevice;
        final byte[] altDsidUtf8;
        final byte[] gsIdmsTokenUtf8;
        final byte[] sessionKeySk;
        final byte[] sessionCookieC;
        final boolean sessionCookieIsString;
        final byte[] idmsDataUtf8;
        final Map<String, AppleGsaResponseHarvester.ContinuationHeader> continuationHeaders;
        final String secondaryActionBagKey;
        final AppleGsaBuddyMlParser.PinViewChallenge buddyMlChallenge;
        AppleGsaHttpClient.UrlBag urlBag;
        boolean urlBagUpdated;
        long serverClockOffsetMs;
        boolean clockOffsetUpdated;

        RequestSnapshot(
                byte[] localDeviceUuidUtf8,
                byte[] localUserUuidHashUpperHexUtf8,
                WatchAccountsInfoCodec.WatchAkDevice watchDevice,
                byte[] altDsidUtf8,
                byte[] gsIdmsTokenUtf8,
                byte[] sessionKeySk,
                byte[] sessionCookieC,
                boolean sessionCookieIsString,
                byte[] idmsDataUtf8,
                Map<String, AppleGsaResponseHarvester.ContinuationHeader> continuationHeaders,
                String secondaryActionBagKey,
                AppleGsaBuddyMlParser.PinViewChallenge buddyMlChallenge,
                AppleGsaHttpClient.UrlBag urlBag,
                long serverClockOffsetMs) {
            this.localDeviceUuidUtf8 = localDeviceUuidUtf8;
            this.localUserUuidHashUpperHexUtf8 = localUserUuidHashUpperHexUtf8;
            this.watchDevice = watchDevice;
            this.altDsidUtf8 = altDsidUtf8;
            this.gsIdmsTokenUtf8 = gsIdmsTokenUtf8;
            this.sessionKeySk = sessionKeySk;
            this.sessionCookieC = sessionCookieC;
            this.sessionCookieIsString = sessionCookieIsString;
            this.idmsDataUtf8 = idmsDataUtf8;
            this.continuationHeaders = continuationHeaders;
            this.secondaryActionBagKey = secondaryActionBagKey;
            this.buddyMlChallenge = buddyMlChallenge;
            this.urlBag = urlBag;
            this.serverClockOffsetMs = serverClockOffsetMs;
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(localDeviceUuidUtf8);
            BridgeCodecSupport.wipe(localUserUuidHashUpperHexUtf8);
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            BridgeCodecSupport.wipe(altDsidUtf8);
            BridgeCodecSupport.wipe(gsIdmsTokenUtf8);
            BridgeCodecSupport.wipe(sessionKeySk);
            BridgeCodecSupport.wipe(sessionCookieC);
            BridgeCodecSupport.wipe(idmsDataUtf8);
            for (AppleGsaResponseHarvester.ContinuationHeader cont : continuationHeaders.values()) {
                cont.wipeValue();
            }
            continuationHeaders.clear();
            if (buddyMlChallenge != null) {
                buddyMlChallenge.close();
            }
        }
    }

    private static final class SrpInitPhaseResult implements AutoCloseable {
        final RetryDirective retry;
        final String selectedProtocol;
        final byte[] salt;
        final int iterations;
        final boolean useSaslPrep;
        final byte[] serverB;
        final byte[] neg1CookieBytes;
        final String neg1CookieString;
        final byte[] channelBindingSc;

        private SrpInitPhaseResult(
                RetryDirective retry,
                String selectedProtocol,
                byte[] salt,
                int iterations,
                boolean useSaslPrep,
                byte[] serverB,
                byte[] neg1CookieBytes,
                String neg1CookieString,
                byte[] channelBindingSc) {
            this.retry = retry;
            this.selectedProtocol = selectedProtocol;
            this.salt = salt;
            this.iterations = iterations;
            this.useSaslPrep = useSaslPrep;
            this.serverB = serverB;
            this.neg1CookieBytes = neg1CookieBytes;
            this.neg1CookieString = neg1CookieString;
            this.channelBindingSc = channelBindingSc;
        }

        static SrpInitPhaseResult retry(RetryDirective retry) {
            return new SrpInitPhaseResult(retry, null, null, 0, false, null, null, null, null);
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(salt);
            BridgeCodecSupport.wipe(serverB);
            BridgeCodecSupport.wipe(neg1CookieBytes);
            BridgeCodecSupport.wipe(channelBindingSc);
        }
    }

    @FunctionalInterface
    private interface LockedUriSupplier {
        URI resolve() throws AuthException;
    }

    private record SecondFactorInvocation(URI targetUri, RequestSnapshot snapshot) { }

    enum TrustedDeviceBodyKind {
        EMPTY,
        PLIST,
        JSON_OBJECT,
        XMLUI_ERROR_ALERT,
        OTHER
    }

    AppleGsaAuthSession(Config config) {
        if (config == null) {
            throw new IllegalArgumentException("Config is required");
        }
        WatchAccountsInfoCodec.WatchAkDevice copiedWatch = null;
        byte[] copiedUuid = null;
        byte[] uuidHash = null;
        boolean ok = false;
        synchronized (config) {
            if (config.isDestroyed()) {
                throw new IllegalStateException("AppleGsaAuthSession config is destroyed");
            }
            try {
                copiedWatch = config.watchDevice == null ? null : config.watchDevice.copy();
                copiedUuid = config.localDeviceUuidUtf8.clone();
                uuidHash = AppleGsaProtocolSupport.computeUpperSha256HexUtf8(copiedUuid);
                ok = true;
            } finally {
                if (!ok) {
                    if (copiedWatch != null) {
                        copiedWatch.destroy();
                    }
                    BridgeCodecSupport.wipe(copiedUuid);
                    BridgeCodecSupport.wipe(uuidHash);
                }
            }
            this.anisetteMode = config.anisetteMode;
            this.watchAnisetteSource = config.watchAnisetteSource;
            this.companionAnisetteSource = config.companionAnisetteSource;
            this.watchDevice = copiedWatch;
            this.localDeviceUuidUtf8 = copiedUuid;
            this.localUserUuidHashUpperHexUtf8 = uuidHash;
            this.companionClientInfo = config.companionClientInfo;
            this.locale = config.locale;
            this.timeZone = config.timeZone;
            this.disregardChannelBindings = config.disregardChannelBindings;
            this.wallClockMs = config.wallClockMs;
            this.random = config.random;
            this.transport = config.transport;
        }
    }

    State state() {
        synchronized (stateLock) {
            return state;
        }
    }

    DiagnosticPhase lastDiagnosticPhase() {
        return lastPhase;
    }

    AnisetteMode anisetteMode() {
        return anisetteMode;
    }

    long serverClockOffsetMs() {
        synchronized (stateLock) {
            return serverClockOffsetMs;
        }
    }

    String secondaryActionDiagnosticTag() {
        synchronized (stateLock) {
            return secondaryActionDiagTag;
        }
    }

    String lastTrustedChallengeKind() {
        return lastTrustedChallengeKind;
    }

    boolean hasBuddyMlChallenge() {
        synchronized (stateLock) {
            return activeBuddyMlChallenge != null;
        }
    }

    boolean hasBuddyMlServerInfo() {
        synchronized (stateLock) {
            return activeBuddyMlChallenge != null && activeBuddyMlChallenge.hasServerInfo();
        }
    }

    String lastSubmitMode() {
        return lastSubmitMode;
    }

    String lastAkAction() {
        return lastAkAction;
    }

    // -------------------------------------------------------------------------
    // Step 1: GSA SRP-6a Sign-In (o="init" -> o="complete" -> M2/np/spd)
    // -------------------------------------------------------------------------

    AuthOutcome beginSignIn(char[] appleId, char[] password) throws IOException {
        if (appleId == null || appleId.length == 0 || password == null || password.length == 0) {
            throw new IllegalArgumentException("Apple ID and password are required");
        }
        RequestSnapshot snap;
        synchronized (stateLock) {
            requireNotClosedLocked();
            requireNotInFlightLocked();
            clearSessionTokensOnlyLocked();
            state = State.IDLE;
            lastPhase = DiagnosticPhase.IDLE;
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        try (RequestSnapshot s = snap) {
            if (s.urlBag == null) {
                lastPhase = DiagnosticPhase.URL_BAG;
                s.urlBag = AppleGsaHttpClient.fetchUrlBag(
                        transport,
                        null,
                        null,
                        companionClientInfo,
                        s.localDeviceUuidUtf8,
                        locale,
                        timeZone);
                s.urlBagUpdated = true;
                checkNotClosed();
            }

            int urlSwitchRetries = 0;
            int anisetteRetries = 0;
            for (int attempt = 0; attempt < 3; attempt++) {
                RetryDirective retry = executeSingleSrpAttempt(s, appleId, password);
                if (retry.outcome != null) {
                    return retry.outcome;
                }
                if (retry.kind == RetryKind.URL_SWITCH) {
                    if (++urlSwitchRetries > 1) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, 435,
                                "GSA URL switch retry limit exceeded");
                    }
                    checkNotClosed();
                    lastPhase = DiagnosticPhase.URL_BAG;
                    s.urlBag = AppleGsaHttpClient.fetchUrlBag(
                            transport,
                            s.altDsidUtf8,
                            retry.urlSwitchData,
                            companionClientInfo,
                            s.localDeviceUuidUtf8,
                            locale,
                            timeZone);
                    s.urlBagUpdated = true;
                    checkNotClosed();
                    continue;
                }
                if (retry.kind == RetryKind.ANISETTE_OR_CLOCK) {
                    if (++anisetteRetries > 1) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, retry.hsc,
                                "GSA Anisette/clock retry limit exceeded");
                    }
                    checkNotClosed();
                    continue;
                }
                throw new AuthException(AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Unexpected SRP retry state");
            }
            throw new AuthException(AuthErrorCode.SERVER_ERROR, null, null, null,
                    "GSA SRP retry limit exceeded");
        } finally {
            synchronized (stateLock) {
                if (state != State.CLOSED) {
                    if (snap.urlBagUpdated) {
                        this.urlBag = snap.urlBag;
                    }
                    if (snap.clockOffsetUpdated) {
                        this.serverClockOffsetMs = snap.serverClockOffsetMs;
                    }
                }
                operationInFlight = false;
            }
        }
    }

    private enum RetryKind {
        NONE,
        URL_SWITCH,
        ANISETTE_OR_CLOCK
    }

    private record RetryDirective(RetryKind kind, String urlSwitchData, Integer hsc, AuthOutcome outcome) {
        static RetryDirective done(AuthOutcome outcome) {
            return new RetryDirective(RetryKind.NONE, null, null, outcome);
        }

        static RetryDirective urlSwitch(String data) {
            return new RetryDirective(RetryKind.URL_SWITCH, data, 435, null);
        }

        static RetryDirective anisetteOrClock(int hsc) {
            return new RetryDirective(RetryKind.ANISETTE_OR_CLOCK, null, hsc, null);
        }
    }

    private RetryDirective executeSingleSrpAttempt(
            RequestSnapshot snap, char[] appleId, char[] password) throws IOException {
        URI gsUri = snap.urlBag.gsServiceUrl();
        String appleIdString = new String(appleId);
        byte[] m1 = null;
        try (AppleGsaSrpClient.SrpExchange srp = AppleGsaSrpClient.SrpExchange.start(random);
             SrpInitPhaseResult init = runSrpInitPhase(snap, gsUri, appleIdString, srp)) {
            if (init.retry != null) {
                return init.retry;
            }
            try {
                m1 = srp.processChallenge(
                        appleId, password, init.selectedProtocol, init.salt,
                        init.iterations, init.useSaslPrep, init.serverB);
            } catch (GeneralSecurityException | IllegalArgumentException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "GSA SRP challenge computation failed",
                        cryptoFailure);
            }
            return runSrpCompletePhase(snap, gsUri, appleIdString, init, m1, appleId, srp);
        } finally {
            BridgeCodecSupport.wipe(m1);
        }
    }

    private SrpInitPhaseResult runSrpInitPhase(
            RequestSnapshot snap,
            URI gsUri,
            String appleIdString,
            AppleGsaSrpClient.SrpExchange srp) throws IOException {
        byte[] a2k = srp.publicKeyA2k();
        byte[] channelBindingSc = null;
        byte[] salt = null;
        byte[] serverB = null;
        byte[] neg1CookieBytes = null;
        String neg1CookieString = null;
        boolean handedOff = false;
        try (AnisettePair anisette = fetchAnisettePair(snap)) {
            Map<String, Object> cpd = buildCpd(snap, anisette);
            LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
            reqDict.put("o", "init");
            reqDict.put("u", appleIdString);
            reqDict.put("ps", OFFERED_PROTOCOLS);
            reqDict.put("A2k", a2k);
            reqDict.put("cpd", cpd);
            if (disregardChannelBindings) {
                reqDict.put("dch", Long.valueOf(1L));
            }
            Map<String, List<String>> headers = buildAuthKitHeaders(snap, anisette, false);
            lastPhase = DiagnosticPhase.SRP_INIT_HTTP;
            try (AppleGsaHttpClient.HttpResponse neg1Resp = postGsaPlist(gsUri, headers, reqDict)) {
                checkNotClosed();
                lastPhase = DiagnosticPhase.SRP_INIT_PARSE;
                Object parsedNeg1 = parseGsaPlistResponse(
                        neg1Resp, "gsInit", "GSA server requested backoff");
                try {
                    Map<?, ?> respMap = AppleGsaProtocolSupport.requireResponseDict(parsedNeg1);
                    RetryDirective statusRetry = inspectStatusAndMaybeRetry(
                            respMap, neg1Resp.statusCode(), false, snap);
                    if (statusRetry != null) {
                        return SrpInitPhaseResult.retry(statusRetry);
                    }
                    if (!disregardChannelBindings) {
                        channelBindingSc = neg1Resp.peerLeafCertSha256();
                        if (channelBindingSc == null || channelBindingSc.length != 32) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, neg1Resp.statusCode(),
                                    "Missing TLS leaf certificate channel binding");
                        }
                    }

                    Object rawSp = respMap.get("sp");
                    if (!(rawSp instanceof String spStr) || !OFFERED_PROTOCOLS.contains(spStr)) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Unsupported SRP protocol selected by GSA server");
                    }

                    Object rawSalt = respMap.get("s");
                    if (!(rawSalt instanceof byte[] sBytes) || sBytes.length == 0
                            || sBytes.length > AppleGsaSrpClient.MAX_SALT_BYTES) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Invalid SRP salt in GSA Neg1");
                    }
                    salt = sBytes.clone();

                    Integer parsedIter = AppleGsaResponseHarvester.extractExactInt(respMap.get("i"));
                    if (parsedIter == null
                            || parsedIter.intValue() < 1
                            || parsedIter.intValue() > AppleGsaSrpClient.MAX_PBKDF2_ITERATIONS) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Invalid SRP iteration count in GSA Neg1");
                    }

                    Object rawB = respMap.get("B");
                    if (!(rawB instanceof byte[] bBytes) || bBytes.length < 32
                            || bBytes.length > AppleGsaSrpClient.PAD_LEN) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Invalid SRP server public key B in GSA Neg1");
                    }
                    serverB = bBytes.clone();

                    boolean useSaslPrep = respMap.get("p") != null;

                    // Preserve exact plist type of Neg1 cookie "c" (String vs byte[]).
                    Object rawCookie = respMap.get("c");
                    if (rawCookie != null) {
                        if (rawCookie instanceof String cs) {
                            neg1CookieString = cs;
                        } else if (rawCookie instanceof byte[] cb) {
                            neg1CookieBytes = cb.clone();
                        } else {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Unexpected plist type for GSA Neg1 cookie c");
                        }
                    }

                    SrpInitPhaseResult result = new SrpInitPhaseResult(
                            null, spStr, salt, parsedIter.intValue(), useSaslPrep,
                            serverB, neg1CookieBytes, neg1CookieString, channelBindingSc);
                    handedOff = true;
                    return result;
                } finally {
                    BoundedXmlPlistParser.wipeDecodedGraph(parsedNeg1);
                }
            }
        } finally {
            BridgeCodecSupport.wipe(a2k);
            if (!handedOff) {
                BridgeCodecSupport.wipe(channelBindingSc);
                BridgeCodecSupport.wipe(salt);
                BridgeCodecSupport.wipe(serverB);
                BridgeCodecSupport.wipe(neg1CookieBytes);
            }
        }
    }

    private RetryDirective runSrpCompletePhase(
            RequestSnapshot snap,
            URI gsUri,
            String appleIdString,
            SrpInitPhaseResult init,
            byte[] m1,
            char[] appleId,
            AppleGsaSrpClient.SrpExchange srp) throws IOException {
        checkNotClosed();
        byte[] serverM2 = null;
        byte[] serverNp = null;
        byte[] spdCiphertext = null;
        try (AnisettePair anisette = fetchAnisettePair(snap)) {
            Map<String, Object> cpd = buildCpd(snap, anisette);
            LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
            reqDict.put("o", "complete");
            reqDict.put("u", appleIdString);
            reqDict.put("M1", m1.clone());
            reqDict.put("cpd", cpd);
            if (init.neg1CookieString != null) {
                reqDict.put("c", init.neg1CookieString);
            } else if (init.neg1CookieBytes != null) {
                reqDict.put("c", init.neg1CookieBytes.clone());
            }
            if (!disregardChannelBindings) {
                reqDict.put("sc", init.channelBindingSc.clone());
            }
            Map<String, List<String>> headers = buildAuthKitHeaders(snap, anisette, false);
            lastPhase = DiagnosticPhase.SRP_COMPLETE_HTTP;
            try (AppleGsaHttpClient.HttpResponse neg2Resp = postGsaPlist(gsUri, headers, reqDict)) {
                checkNotClosed();
                if (!disregardChannelBindings) {
                    byte[] neg2Cert = neg2Resp.peerLeafCertSha256();
                    try {
                        if (neg2Cert != null && !MessageDigest.isEqual(init.channelBindingSc, neg2Cert)) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, neg2Resp.statusCode(),
                                    "TLS leaf certificate changed between Neg1 and Neg2");
                        }
                    } finally {
                        BridgeCodecSupport.wipe(neg2Cert);
                    }
                }
                lastPhase = DiagnosticPhase.SRP_COMPLETE_PARSE;
                Object parsedNeg2 = parseGsaPlistResponse(
                        neg2Resp, "gsComplete", "GSA server requested backoff");
                try {
                    Map<?, ?> respMap = AppleGsaProtocolSupport.requireResponseDict(parsedNeg2);
                    // Check error/retry Status BEFORE requiring M2/np/spd.
                    RetryDirective statusRetry = inspectStatusAndMaybeRetry(
                            respMap, neg2Resp.statusCode(), true, snap);
                    if (statusRetry != null) {
                        return statusRetry;
                    }
                    Map<?, ?> statusMap = respMap.get("Status") instanceof Map<?, ?> sm ? sm : null;
                    Map<?, ?> statusSource = statusMap != null ? statusMap : respMap;
                    Integer hsc = AppleGsaResponseHarvester.extractExactInt(statusSource.get("hsc"));
                    int effectiveHsc = hsc != null ? hsc.intValue() : 200;

                    Object rawM2 = respMap.get("M2");
                    Object rawNp = respMap.get("np");
                    Object rawSpd = respMap.get("spd");
                    if (!(rawM2 instanceof byte[] m2Bytes) || m2Bytes.length != 32
                            || !(rawNp instanceof byte[] npBytes) || npBytes.length != 32
                            || !(rawSpd instanceof byte[] spdBytes) || spdBytes.length == 0) {
                        srp.destroy();
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, effectiveHsc,
                                "Missing mandatory M2, np, or spd in GSA complete response");
                    }
                    serverM2 = m2Bytes.clone();
                    serverNp = npBytes.clone();
                    spdCiphertext = spdBytes.clone();

                    return decryptAndStageSpd(
                            srp, init, serverM2, serverNp, spdCiphertext,
                            appleId, neg2Resp, effectiveHsc, statusSource, snap);
                } finally {
                    BoundedXmlPlistParser.wipeDecodedGraph(parsedNeg2);
                }
            }
        } finally {
            BridgeCodecSupport.wipe(serverM2);
            BridgeCodecSupport.wipe(serverNp);
            BridgeCodecSupport.wipe(spdCiphertext);
        }
    }

    private RetryDirective decryptAndStageSpd(
            AppleGsaSrpClient.SrpExchange srp,
            SrpInitPhaseResult init,
            byte[] serverM2,
            byte[] serverNp,
            byte[] spdCiphertext,
            char[] appleId,
            AppleGsaHttpClient.HttpResponse neg2Resp,
            int effectiveHsc,
            Map<?, ?> statusSource,
            RequestSnapshot snap) throws IOException {
        byte[] spdPlaintext = null;
        lastPhase = DiagnosticPhase.SPD_DECRYPT;
        try {
            // Verify M2 and np BEFORE decrypting spd; srp destroys keys immediately on error.
            try {
                spdPlaintext = srp.verifyServerAndDecryptSpd(
                        serverM2,
                        serverNp,
                        spdCiphertext,
                        OFFERED_PROTOCOLS,
                        disregardChannelBindings,
                        init.selectedProtocol,
                        disregardChannelBindings ? null : init.channelBindingSc);
            } catch (GeneralSecurityException | IllegalArgumentException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "GSA server cryptographic verification failed",
                        cryptoFailure);
            }

            // Parse & validate ALL spd fields and Neg2 headers into an isolated wipeable
            // staging bundle BEFORE touching session state (atomic commit / zero partial leak).
            try (AppleGsaResponseHarvester.HarvestedData harvested =
                         new AppleGsaResponseHarvester.HarvestedData()) {
                AppleGsaResponseHarvester.extractVerifiedSpdInto(spdPlaintext, harvested);
                AppleGsaResponseHarvester.replaceBytesField(
                        harvested.appleIdUtf8,
                        AppleGsaProtocolSupport.encodeCharsUtf8(appleId),
                        v -> harvested.appleIdUtf8 = v);
                AppleGsaResponseHarvester.harvestResponseHeadersInto(neg2Resp, harvested);

                if (harvested.altDsidUtf8 == null || harvested.altDsidUtf8.length == 0
                        || harvested.gsIdmsTokenUtf8 == null
                        || harvested.gsIdmsTokenUtf8.length == 0) {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, effectiveHsc,
                            "Verified GSA spd missing mandatory adsid or GsIdmsToken");
                }

                String nextSecondaryBagKey = null;
                String nextSecondaryDiagTag = null;
                State targetState;
                if (effectiveHsc == 409) {
                    Object rawAu = statusSource.get("au");
                    String au = null;
                    if (rawAu instanceof String auText
                            && !auText.isEmpty() && auText.length() <= 64
                            && !BridgeCodecSupport.hasControlChar(auText)) {
                        au = auText;
                    }
                    if (rawAu == null) {
                        nextSecondaryDiagTag = "absent";
                    } else if ("trustedDeviceSecondaryAuth".equals(rawAu)) {
                        nextSecondaryDiagTag = "trustedDeviceSecondaryAuth";
                    } else if ("secondaryAuth".equals(rawAu)) {
                        nextSecondaryDiagTag = "secondaryAuth";
                    } else {
                        nextSecondaryDiagTag = "other";
                    }
                    nextSecondaryBagKey = au != null ? au : "secondaryAuth";
                    targetState = State.AWAITING_SECOND_FACTOR;
                } else {
                    targetState = State.AUTHENTICATED;
                }

                synchronized (stateLock) {
                    requireNotClosedLocked();
                    if (snap.urlBagUpdated) {
                        this.urlBag = snap.urlBag;
                    }
                    if (snap.clockOffsetUpdated) {
                        this.serverClockOffsetMs = snap.serverClockOffsetMs;
                    }
                    commitHarvestedLocked(harvested);
                    updatedAtEpochMs = wallClockMs.getAsLong();
                    secondaryActionBagKey = nextSecondaryBagKey;
                    secondaryActionDiagTag = nextSecondaryDiagTag;
                    state = targetState;
                    if (targetState == State.AWAITING_SECOND_FACTOR) {
                        return RetryDirective.done(
                                new AuthOutcome.TwoFactorRequired(secondaryActionBagKey));
                    }
                    return RetryDirective.done(
                            new AuthOutcome.Authenticated(sanitizedStatusLocked()));
                }
            }
        } finally {
            BridgeCodecSupport.wipe(spdPlaintext);
        }
    }

    // -------------------------------------------------------------------------
    // Step 2: HSA2 Second-Factor Flows (Trusted Device & SMS)
    // -------------------------------------------------------------------------

    private SecondFactorInvocation acquireSecondFactorSnapshotLocked(
            DiagnosticPhase entryPhase, LockedUriSupplier uriSupplier)
            throws AuthException {
        synchronized (stateLock) {
            requireStateLocked(State.AWAITING_SECOND_FACTOR);
            requireNotInFlightLocked();
            lastPhase = entryPhase;
            URI resolved = uriSupplier != null ? uriSupplier.resolve() : null;
            operationInFlight = true;
            try {
                return new SecondFactorInvocation(resolved, captureSnapshotLocked());
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }
    }

    private AuthOutcome.Authenticated executeJsonSecondFactorCall(
            DiagnosticPhase phase,
            RequestSnapshot snap,
            String method,
            URI targetUri,
            String contentType,
            byte[] requestBody,
            boolean transitionToAuthenticated,
            String backoffMessage,
            String httpErrorPrefix) throws IOException {
        try (AnisettePair anisette = fetchAnisettePair(snap, false)) {
            lastPhase = phase;
            if (transitionToAuthenticated) {
                lastSubmitMode = "smsJson";
                lastAkAction = "none";
            }
            Map<String, List<String>> headers = buildAuthKitHeaders(snap, anisette, true);
            headers.put("Accept", List.of("application/json"));
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    method, targetUri, AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, contentType, requestBody, AppleGsaProtocolSupport.MAX_JSON_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 AppleGsaResponseHarvester.HarvestedData contHarvested =
                         new AppleGsaResponseHarvester.HarvestedData();
                 AppleGsaResponseHarvester.HarvestedData fullHarvested =
                         new AppleGsaResponseHarvester.HarvestedData()) {
                if (transitionToAuthenticated) {
                    lastAkAction = AppleGsaProtocolSupport.normalizeAkAction(
                            resp.firstHeader("X-Apple-AK-Action"));
                }
                AppleGsaResponseHarvester.harvestContinuationHeadersOnlyInto(resp, contHarvested);
                int status = resp.statusCode();
                byte[] respBody = resp.body();
                try {
                    if (status == 503) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503, backoffMessage);
                    }
                    if (respBody.length > 0) {
                        Object decoded;
                        try {
                            decoded = AppleGsaHttpClient.decodeJsonBounded(
                                    respBody, AppleGsaProtocolSupport.MAX_JSON_BYTES, 1024);
                        } catch (IOException parseFailure) {
                            commitContinuationAndCheckClosed(contHarvested);
                            if (status < 200 || status >= 300) {
                                throw new AuthException(
                                        AuthErrorCode.SERVER_ERROR, null, null, status,
                                        httpErrorPrefix + status);
                            }
                            throw parseFailure;
                        }
                        if (decoded instanceof Map<?, ?> map) {
                            try {
                                AppleGsaProtocolSupport.checkJsonServiceErrors(map, status);
                            } catch (AuthException serviceErr) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw serviceErr;
                            }
                            if (transitionToAuthenticated && status >= 200 && status < 300) {
                                try {
                                    AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(map, fullHarvested);
                                } catch (AuthException harvestErr) {
                                    commitContinuationAndCheckClosed(contHarvested);
                                    throw harvestErr;
                                }
                            }
                        }
                    }
                    if (status < 200 || status >= 300) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                httpErrorPrefix + status);
                    }
                } finally {
                    BridgeCodecSupport.wipe(respBody);
                }

                // Direct post-2FA HTTP response header harvesting (NO SRP complete re-run).
                AppleGsaResponseHarvester.harvestResponseHeadersInto(resp, fullHarvested);
                synchronized (stateLock) {
                    requireNotClosedLocked();
                    if (transitionToAuthenticated) {
                        clearPreSecondFactorTokensLocked();
                    }
                    commitHarvestedLocked(fullHarvested);
                    if (transitionToAuthenticated) {
                        lastMasterTokenUpgraded = fullHarvested.masterTokenUpgraded;
                        updatedAtEpochMs = wallClockMs.getAsLong();
                        state = State.AUTHENTICATED;
                        return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                    }
                    return null;
                }
            }
        }
    }

    List<TrustedPhoneNumber> triggerTrustedDeviceChallenge() throws IOException {
        SecondFactorInvocation inv = acquireSecondFactorSnapshotLocked(
                DiagnosticPhase.TWO_FACTOR_TRIGGER, this::resolveTrustedDeviceTriggerUriLocked);
        try (RequestSnapshot s = inv.snapshot();
             AnisettePair anisette = fetchAnisettePair(s, false)) {
            lastPhase = DiagnosticPhase.TWO_FACTOR_TRIGGER;
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("Accept", List.of("application/x-buddyml"));
            AppleGsaBuddyMlParser.PinViewChallenge nextBuddyMlChallenge = null;
            String challengeKind = "other";
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "GET", inv.targetUri(), AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, null, null, AppleGsaProtocolSupport.MAX_PLIST_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 AppleGsaResponseHarvester.HarvestedData contHarvested =
                         new AppleGsaResponseHarvester.HarvestedData();
                 AppleGsaResponseHarvester.HarvestedData fullHarvested =
                         new AppleGsaResponseHarvester.HarvestedData()) {
                AppleGsaResponseHarvester.harvestContinuationHeadersOnlyInto(resp, contHarvested);
                int status = resp.statusCode();
                byte[] respBody = resp.body();
                List<TrustedPhoneNumber> phones = List.of();
                try {
                    if (status == 503) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "HSA2 server requested backoff");
                    }
                    TrustedDeviceBodyKind kind = classifyTrustedDeviceBody(respBody);
                    if (status < 200 || status >= 300) {
                        if (kind == TrustedDeviceBodyKind.JSON_OBJECT) {
                            Object decoded = null;
                            try {
                                decoded = AppleGsaHttpClient.decodeJsonBounded(
                                        respBody, AppleGsaProtocolSupport.MAX_JSON_BYTES, 1024);
                            } catch (IOException ignored) {
                                // Ignore unparseable error body; fall through to HTTP SERVER_ERROR.
                            }
                            if (decoded instanceof Map<?, ?> map) {
                                try {
                                    AppleGsaProtocolSupport.checkJsonServiceErrors(map, status);
                                } catch (AuthException serviceErr) {
                                    commitContinuationAndCheckClosed(contHarvested);
                                    throw serviceErr;
                                }
                            }
                        } else if (kind == TrustedDeviceBodyKind.PLIST) {
                            Object parsed = null;
                            try {
                                parsed = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                                        respBody,
                                        AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                                        AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                                        AppleGsaProtocolSupport.MAX_PLIST_NODES);
                            } catch (IOException ignored) {
                                // Ignore unparseable error body; fall through to HTTP SERVER_ERROR.
                            }
                            if (parsed != null) {
                                try {
                                    if (parsed instanceof Map<?, ?> rootMap) {
                                        Object rawResp = rootMap.get("Response");
                                        Map<?, ?> respMap = rawResp == null
                                                ? rootMap
                                                : (rawResp instanceof Map<?, ?> rm ? rm : null);
                                        if (respMap != null) {
                                            try {
                                                AppleGsaProtocolSupport.inspectNonRetryStatus(
                                                        respMap, status);
                                            } catch (AuthException statusErr) {
                                                commitContinuationAndCheckClosed(contHarvested);
                                                throw statusErr;
                                            }
                                        }
                                    }
                                } finally {
                                    BoundedXmlPlistParser.wipeDecodedGraph(parsed);
                                }
                            }
                        }
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Trusted-device challenge failed with HTTP " + status);
                    }

                    if (kind == TrustedDeviceBodyKind.EMPTY) {
                        challengeKind = "empty";
                    } else if (kind == TrustedDeviceBodyKind.JSON_OBJECT) {
                        Object decoded;
                        try {
                            decoded = AppleGsaHttpClient.decodeJsonBounded(
                                    respBody, AppleGsaProtocolSupport.MAX_JSON_BYTES, 1024);
                        } catch (IOException parseFailure) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw parseFailure;
                        }
                        if (!(decoded instanceof Map<?, ?> map)) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                    "Trusted-device challenge response is not a JSON object");
                        }
                        try {
                            AppleGsaProtocolSupport.checkJsonServiceErrors(map, status);
                        } catch (AuthException serviceErr) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw serviceErr;
                        }
                        phones = AppleGsaProtocolSupport.parseTrustedPhoneNumbers(map);
                        challengeKind = "json";
                    } else if (kind == TrustedDeviceBodyKind.PLIST) {
                        Object parsed;
                        try {
                            parsed = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                                    respBody,
                                    AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                                    AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                                    AppleGsaProtocolSupport.MAX_PLIST_NODES);
                        } catch (IOException parseFailure) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw parseFailure;
                        }
                        try {
                            if (!(parsed instanceof Map<?, ?> rootMap)) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                        "Unexpected non-dictionary trusted-device plist response");
                            }
                            Object rawResp = rootMap.get("Response");
                            Map<?, ?> respMap;
                            if (rawResp == null) {
                                respMap = rootMap;
                            } else if (rawResp instanceof Map<?, ?> rm) {
                                respMap = rm;
                            } else {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                        "Unexpected non-dictionary Response in trusted-device plist");
                            }
                            try {
                                AppleGsaProtocolSupport.inspectNonRetryStatus(respMap, status);
                            } catch (AuthException statusErr) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw statusErr;
                            }
                            phones = AppleGsaProtocolSupport.parseTrustedPhoneNumbers(respMap);
                            challengeKind = "plist";
                        } finally {
                            BoundedXmlPlistParser.wipeDecodedGraph(parsed);
                        }
                    } else if (kind == TrustedDeviceBodyKind.XMLUI_ERROR_ALERT) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Trusted-device challenge returned error alert");
                    } else if (AppleGsaBuddyMlParser.looksLikeXmlUi(respBody)) {
                        try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                                     AppleGsaBuddyMlParser.parse(respBody, inv.targetUri())) {
                            if (parsed.hasChallenge()) {
                                nextBuddyMlChallenge = parsed.challenge().copy();
                                challengeKind = "buddyMlPinView";
                            } else {
                                challengeKind = "xmluiNoPinView";
                            }
                        } catch (AppleGsaBuddyMlParser.UnsafePinViewException unsafe) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                    "Blocked unsafe BuddyML pinView response");
                        } catch (AppleGsaBuddyMlParser.SyntaxException ignored) {
                            challengeKind = "xmluiNoPinView";
                        }
                    } else {
                        challengeKind = "other";
                    }
                } finally {
                    BridgeCodecSupport.wipe(respBody);
                }

                // Direct post-2FA HTTP response header harvesting (stay in AWAITING_SECOND_FACTOR).
                AppleGsaResponseHarvester.harvestResponseHeadersInto(resp, fullHarvested);
                synchronized (stateLock) {
                    requireNotClosedLocked();
                    commitHarvestedLocked(fullHarvested);
                    clearBuddyMlChallengeLocked();
                    activeBuddyMlChallenge = nextBuddyMlChallenge;
                    nextBuddyMlChallenge = null;
                    lastTrustedChallengeKind = challengeKind;
                    return phones;
                }
            } finally {
                if (nextBuddyMlChallenge != null) {
                    nextBuddyMlChallenge.close();
                }
            }
        } finally {
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    static TrustedDeviceBodyKind classifyTrustedDeviceBody(byte[] body) {
        if (body == null || body.length == 0) {
            return TrustedDeviceBodyKind.EMPTY;
        }
        int len = body.length;
        if (len >= 8
                && body[0] == 'b' && body[1] == 'p' && body[2] == 'l' && body[3] == 'i'
                && body[4] == 's' && body[5] == 't' && body[6] == '0' && body[7] == '0') {
            return TrustedDeviceBodyKind.PLIST;
        }
        int pos = 0;
        if (len >= 3
                && (body[0] & 0xFF) == 0xEF
                && (body[1] & 0xFF) == 0xBB
                && (body[2] & 0xFF) == 0xBF) {
            pos = 3;
        }
        pos = skipAsciiWhitespace(body, pos, len);
        if (pos >= len) {
            return TrustedDeviceBodyKind.EMPTY;
        }
        if (body[pos] == '{') {
            return TrustedDeviceBodyKind.JSON_OBJECT;
        }
        if (body[pos] != '<') {
            return TrustedDeviceBodyKind.OTHER;
        }

        while (pos < len) {
            pos = skipAsciiWhitespace(body, pos, len);
            if (pos >= len || body[pos] != '<') {
                return TrustedDeviceBodyKind.OTHER;
            }
            if (startsWithAscii(body, pos, len, "<?")) {
                int end = indexOfAscii2(body, pos + 2, len, '?', '>');
                if (end < 0) {
                    return TrustedDeviceBodyKind.OTHER;
                }
                pos = end + 2;
            } else if (startsWithAscii(body, pos, len, "<!--")) {
                int end = indexOfAscii3(body, pos + 4, len, '-', '-', '>');
                if (end < 0) {
                    return TrustedDeviceBodyKind.OTHER;
                }
                pos = end + 3;
            } else if (startsWithAsciiIgnoreCase(body, pos, len, "<!DOCTYPE")) {
                int end = indexOfByte(body, pos + 9, len, (byte) '>');
                int limit = end < 0 ? len : end;
                if (indexOfByte(body, pos + 9, limit, (byte) '[') >= 0) {
                    // Fail closed: route internal DTD subset to BoundedXmlPlistParser for rejection.
                    return TrustedDeviceBodyKind.PLIST;
                }
                if (end < 0) {
                    return TrustedDeviceBodyKind.OTHER;
                }
                pos = end + 1;
            } else {
                break;
            }
        }
        if (pos >= len || body[pos] != '<') {
            return TrustedDeviceBodyKind.OTHER;
        }
        int tagStart = skipAsciiWhitespace(body, pos + 1, len);
        if (startsWithAscii(body, tagStart, len, "plist")) {
            int after = tagStart + 5;
            if (after < len) {
                byte next = body[after];
                if (next == '>' || next == '/' || isAsciiWhitespace(next)) {
                    return TrustedDeviceBodyKind.PLIST;
                }
            }
        }
        if (startsWithAsciiIgnoreCase(body, tagStart, len, "xmlui")) {
            int after = tagStart + 5;
            if (after < len) {
                byte next = body[after];
                if (next == '>' || next == '/' || isAsciiWhitespace(next)) {
                    return classifyXmluiBody(body, pos, len);
                }
            }
        }
        return TrustedDeviceBodyKind.OTHER;
    }

    private static TrustedDeviceBodyKind classifyXmluiBody(byte[] body, int startPos, int len) {
        boolean hasAlert = false;
        int i = startPos;
        while (i < len) {
            int lt = indexOfByte(body, i, len, (byte) '<');
            if (lt < 0) {
                break;
            }
            i = lt;
            if (startsWithAscii(body, i, len, "<!--")) {
                int end = indexOfAscii3(body, i + 4, len, '-', '-', '>');
                if (end < 0) {
                    break;
                }
                i = end + 3;
                continue;
            }
            if (startsWithAscii(body, i, len, "<?")) {
                int end = indexOfAscii2(body, i + 2, len, '?', '>');
                if (end < 0) {
                    break;
                }
                i = end + 2;
                continue;
            }
            if (startsWithAscii(body, i, len, "<![CDATA[")) {
                int end = indexOfAscii3(body, i + 9, len, ']', ']', '>');
                if (end < 0) {
                    break;
                }
                i = end + 3;
                continue;
            }
            int nameStart = i + 1;
            if (startsWithAsciiIgnoreCase(body, nameStart, len, "page")) {
                int after = nameStart + 4;
                if (after < len) {
                    byte next = body[after];
                    if (next == '>' || next == '/' || isAsciiWhitespace(next)) {
                        return TrustedDeviceBodyKind.OTHER;
                    }
                }
            } else if (startsWithAsciiIgnoreCase(body, nameStart, len, "alert")) {
                int after = nameStart + 5;
                if (after < len) {
                    byte next = body[after];
                    if (next == '>' || next == '/' || isAsciiWhitespace(next)) {
                        hasAlert = true;
                    }
                }
            }
            int j = i + 1;
            byte quote = 0;
            while (j < len) {
                byte b = body[j];
                if (quote == 0) {
                    if (b == '\'' || b == '"') {
                        quote = b;
                    } else if (b == '>') {
                        break;
                    }
                } else if (b == quote) {
                    quote = 0;
                }
                j++;
            }
            if (j >= len) {
                break;
            }
            i = j + 1;
        }
        return hasAlert ? TrustedDeviceBodyKind.XMLUI_ERROR_ALERT : TrustedDeviceBodyKind.OTHER;
    }

    private static boolean isAsciiWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n';
    }

    private static int skipAsciiWhitespace(byte[] bytes, int pos, int len) {
        while (pos < len && isAsciiWhitespace(bytes[pos])) {
            pos++;
        }
        return pos;
    }

    private static boolean startsWithAscii(byte[] bytes, int pos, int len, String ascii) {
        int n = ascii.length();
        if (pos + n > len) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if (bytes[pos + i] != (byte) ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithAsciiIgnoreCase(byte[] bytes, int pos, int len, String ascii) {
        int n = ascii.length();
        if (pos + n > len) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            int b = bytes[pos + i] & 0xFF;
            int expected = ascii.charAt(i);
            if (b >= 'a' && b <= 'z') {
                b -= ('a' - 'A');
            }
            if (expected >= 'a' && expected <= 'z') {
                expected -= ('a' - 'A');
            }
            if (b != expected) {
                return false;
            }
        }
        return true;
    }

    private static int indexOfByte(byte[] bytes, int from, int to, byte target) {
        for (int i = from; i < to; i++) {
            if (bytes[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfAscii2(byte[] bytes, int from, int to, char c0, char c1) {
        for (int i = from; i + 1 < to; i++) {
            if (bytes[i] == (byte) c0 && bytes[i + 1] == (byte) c1) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfAscii3(byte[] bytes, int from, int to, char c0, char c1, char c2) {
        for (int i = from; i + 2 < to; i++) {
            if (bytes[i] == (byte) c0 && bytes[i + 1] == (byte) c1 && bytes[i + 2] == (byte) c2) {
                return i;
            }
        }
        return -1;
    }

    AuthOutcome.Authenticated submitTrustedDeviceCode(char[] code) throws IOException {
        AppleGsaProtocolSupport.validateSixDigitCode(code);
        SecondFactorInvocation inv = acquireSecondFactorSnapshotLocked(
                DiagnosticPhase.TWO_FACTOR_SUBMIT,
                () -> {
                    URI targetUri;
                    if (activeBuddyMlChallenge != null) {
                        targetUri = activeBuddyMlChallenge.submitUri();
                        if (!AppleGsaHttpClient.isAllowedAppleHttpsUri(targetUri)) {
                            throw new AuthException(AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Blocked BuddyML pinView URL");
                        }
                    } else {
                        targetUri = urlBag != null
                                ? urlBag.validateCodeUrl()
                                : AppleGsaHttpClient.DEFAULT_VALIDATE_CODE_URI;
                        if (!AppleGsaHttpClient.isAllowedAppleHttpsUri(targetUri)) {
                            throw new AuthException(AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Blocked validateCode URL");
                        }
                    }
                    return targetUri;
                });

        try (RequestSnapshot s = inv.snapshot()) {
            if (s.buddyMlChallenge != null) {
                return submitBuddyMlCode(code, inv, s);
            }
            return submitValidateCode(code, inv, s);
        } finally {
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    private AuthOutcome.Authenticated submitBuddyMlCode(
            char[] code, SecondFactorInvocation inv, RequestSnapshot s) throws IOException {
        try (AnisettePair anisette = fetchAnisettePair(s, false)) {
            lastPhase = DiagnosticPhase.TWO_FACTOR_SUBMIT;
            lastSubmitMode = "buddyMl";
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("Accept", List.of("application/x-buddyml"));

            AppleGsaBuddyMlParser.PinViewChallenge challenge = s.buddyMlChallenge;
            byte[] bodyBytes = null;
            AppleGsaBuddyMlParser.PinViewChallenge refreshedChallenge = null;
            try {
                Map<String, byte[]> updateInfoCopy = null;
                Map<String, byte[]> serverInfoCopy = null;
                try {
                    LinkedHashMap<String, Object> postback = new LinkedHashMap<>();
                    updateInfoCopy = challenge.copyUpdateInfo();
                    for (Map.Entry<String, byte[]> entry : updateInfoCopy.entrySet()) {
                        postback.put(entry.getKey(),
                                new String(entry.getValue(), StandardCharsets.UTF_8));
                    }
                    postback.put(challenge.pinFieldId(), new String(code));
                    serverInfoCopy = challenge.copyServerInfo();
                    if (!serverInfoCopy.isEmpty()) {
                        LinkedHashMap<String, Object> serverInfoDict = new LinkedHashMap<>();
                        for (Map.Entry<String, byte[]> entry : serverInfoCopy.entrySet()) {
                            serverInfoDict.put(entry.getKey(),
                                    new String(entry.getValue(), StandardCharsets.UTF_8));
                        }
                        postback.put("serverInfo", serverInfoDict);
                    }
                    bodyBytes = BoundedXmlPlistParser.encodeXmlPlist(
                            postback,
                            AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                            AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                            AppleGsaProtocolSupport.MAX_PLIST_NODES);
                } finally {
                    AppleGsaBuddyMlParser.wipeByteMap(updateInfoCopy);
                    AppleGsaBuddyMlParser.wipeByteMap(serverInfoCopy);
                }

                lastAkAction = "none";
                try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                        challenge.httpMethod(), inv.targetUri(),
                        AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                        headers, "application/x-plist", bodyBytes,
                        AppleGsaProtocolSupport.MAX_PLIST_BYTES);
                     AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                     AppleGsaResponseHarvester.HarvestedData contHarvested =
                             new AppleGsaResponseHarvester.HarvestedData();
                     AppleGsaResponseHarvester.HarvestedData fullHarvested =
                             new AppleGsaResponseHarvester.HarvestedData()) {
                    int status = resp.statusCode();
                    String akAction = AppleGsaProtocolSupport.normalizeAkAction(
                            resp.firstHeader("X-Apple-AK-Action"));
                    lastAkAction = akAction;
                    AppleGsaResponseHarvester.harvestContinuationHeadersOnlyInto(resp, contHarvested);

                    if (status == 503) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "HSA2 validation server requested backoff");
                    }
                    if ("cancel".equals(akAction)
                            || "teardown".equals(akAction)
                            || "delete".equals(akAction)) {
                        synchronized (stateLock) {
                            requireNotClosedLocked();
                            commitContinuationOnlyLocked(contHarvested);
                            clearBuddyMlChallengeLocked();
                        }
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Trusted-device BuddyML verification terminated");
                    }

                    TrustedDeviceBodyKind kind;
                    boolean isXmlUi = false;
                    boolean hasAlert = false;
                    byte[] respBody = resp.body();
                    try {
                        kind = classifyTrustedDeviceBody(respBody);
                        if (kind == TrustedDeviceBodyKind.JSON_OBJECT) {
                            Object decoded = null;
                            try {
                                decoded = AppleGsaHttpClient.decodeJsonBounded(
                                        respBody, AppleGsaProtocolSupport.MAX_JSON_BYTES, 1024);
                            } catch (IOException parseFailure) {
                                if (status >= 200 && status < 300) {
                                    commitContinuationAndCheckClosed(contHarvested);
                                    throw parseFailure;
                                }
                            }
                            if (decoded != null) {
                                if (!(decoded instanceof Map<?, ?> map)) {
                                    if (status >= 200 && status < 300) {
                                        commitContinuationAndCheckClosed(contHarvested);
                                        throw new AuthException(
                                                AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                                "Unexpected non-object BuddyML JSON response");
                                    }
                                } else {
                                    try {
                                        AppleGsaProtocolSupport.checkJsonServiceErrors(map, status);
                                    } catch (AuthException serviceErr) {
                                        commitContinuationAndCheckClosed(contHarvested);
                                        throw serviceErr;
                                    }
                                    if (status >= 200 && status < 300) {
                                        try {
                                            AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(
                                                    map, fullHarvested);
                                        } catch (AuthException harvestErr) {
                                            commitContinuationAndCheckClosed(contHarvested);
                                            throw harvestErr;
                                        }
                                    }
                                }
                            }
                        } else if (kind == TrustedDeviceBodyKind.PLIST) {
                            Object parsed = null;
                            try {
                                parsed = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                                        respBody,
                                        AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                                        AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                                        AppleGsaProtocolSupport.MAX_PLIST_NODES);
                            } catch (IOException parseFailure) {
                                if (status >= 200 && status < 300) {
                                    commitContinuationAndCheckClosed(contHarvested);
                                    throw parseFailure;
                                }
                            }
                            if (parsed != null) {
                                try {
                                    Map<?, ?> respMap = null;
                                    if (!(parsed instanceof Map<?, ?> rootMap)) {
                                        if (status >= 200 && status < 300) {
                                            commitContinuationAndCheckClosed(contHarvested);
                                            throw new AuthException(
                                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                                    "Unexpected non-dictionary BuddyML plist response");
                                        }
                                    } else {
                                        Object rawResp = rootMap.get("Response");
                                        if (rawResp == null) {
                                            respMap = rootMap;
                                        } else if (rawResp instanceof Map<?, ?> rm) {
                                            respMap = rm;
                                        } else if (status >= 200 && status < 300) {
                                            commitContinuationAndCheckClosed(contHarvested);
                                            throw new AuthException(
                                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                                    "Unexpected non-dictionary Response in BuddyML plist");
                                        }
                                    }
                                    if (respMap != null) {
                                        try {
                                            AppleGsaProtocolSupport.inspectNonRetryStatus(
                                                    respMap, status);
                                        } catch (AuthException statusErr) {
                                            commitContinuationAndCheckClosed(contHarvested);
                                            throw statusErr;
                                        }
                                        if (status >= 200 && status < 300) {
                                            try {
                                                AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(
                                                        respMap, fullHarvested);
                                            } catch (AuthException harvestErr) {
                                                commitContinuationAndCheckClosed(contHarvested);
                                                throw harvestErr;
                                            }
                                        }
                                    }
                                } finally {
                                    BoundedXmlPlistParser.wipeDecodedGraph(parsed);
                                }
                            }
                        } else if (kind == TrustedDeviceBodyKind.XMLUI_ERROR_ALERT
                                || AppleGsaBuddyMlParser.looksLikeXmlUi(respBody)) {
                            try (AppleGsaBuddyMlParser.ParsedBuddyMl parsed =
                                         AppleGsaBuddyMlParser.parse(respBody, inv.targetUri())) {
                                isXmlUi = parsed.isXmlUi();
                                hasAlert = parsed.hasAlert()
                                        || kind == TrustedDeviceBodyKind.XMLUI_ERROR_ALERT;
                                if (parsed.hasChallenge()) {
                                    refreshedChallenge = parsed.challenge().copy();
                                }
                            } catch (AppleGsaBuddyMlParser.UnsafePinViewException unsafe) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                        "Blocked unsafe BuddyML pinView response");
                            } catch (AppleGsaBuddyMlParser.SyntaxException ignored) {
                                isXmlUi = true;
                                hasAlert = (kind == TrustedDeviceBodyKind.XMLUI_ERROR_ALERT);
                            }
                        }
                    } finally {
                        BridgeCodecSupport.wipe(respBody);
                    }

                    if (status < 200 || status >= 300) {
                        boolean retryableAction = "none".equals(akAction)
                                || "read".equals(akAction)
                                || "continue".equals(akAction);
                        if ((status == 400 || status == 409 || status == 412)
                                && retryableAction
                                && isXmlUi
                                && (hasAlert || refreshedChallenge != null)) {
                            synchronized (stateLock) {
                                requireNotClosedLocked();
                                commitContinuationOnlyLocked(contHarvested);
                                if (refreshedChallenge != null) {
                                    clearBuddyMlChallengeLocked();
                                    activeBuddyMlChallenge = refreshedChallenge;
                                    refreshedChallenge = null;
                                }
                            }
                            throw new AuthException(
                                    AuthErrorCode.INVALID_SECOND_FACTOR_CODE, null, null, status,
                                    "Trusted-device BuddyML requested code retry");
                        }
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Trusted-device code validation failed with HTTP " + status);
                    }

                    // Direct post-2FA HTTP response header harvesting (NO SRP complete re-run); 2xx only.
                    AppleGsaResponseHarvester.harvestResponseHeadersInto(resp, fullHarvested);

                    if ("complete".equals(akAction) || fullHarvested.masterTokenUpgraded) {
                        synchronized (stateLock) {
                            requireNotClosedLocked();
                            clearPreSecondFactorTokensLocked();
                            commitHarvestedLocked(fullHarvested);
                            lastMasterTokenUpgraded = fullHarvested.masterTokenUpgraded;
                            updatedAtEpochMs = wallClockMs.getAsLong();
                            state = State.AUTHENTICATED;
                            return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                        }
                    }
                    if ("start-icsc".equals(akAction) || "mk-validation".equals(akAction)) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Unsupported follow-up AuthKit ServerUI step");
                    }
                    if (isXmlUi) {
                        boolean retryableAction = "none".equals(akAction)
                                || "read".equals(akAction)
                                || "continue".equals(akAction);
                        if ((hasAlert || refreshedChallenge != null) && retryableAction) {
                            synchronized (stateLock) {
                                requireNotClosedLocked();
                                commitContinuationOnlyLocked(contHarvested);
                                if (refreshedChallenge != null) {
                                    clearBuddyMlChallengeLocked();
                                    activeBuddyMlChallenge = refreshedChallenge;
                                    refreshedChallenge = null;
                                }
                            }
                            throw new AuthException(
                                    AuthErrorCode.INVALID_SECOND_FACTOR_CODE, null, null, status,
                                    "Trusted-device BuddyML requested code retry");
                        }
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "Unexpected non-final BuddyML response");
                    }
                    if ("none".equals(akAction)
                            && (kind == TrustedDeviceBodyKind.EMPTY
                                    || kind == TrustedDeviceBodyKind.JSON_OBJECT
                                    || kind == TrustedDeviceBodyKind.PLIST)) {
                        synchronized (stateLock) {
                            requireNotClosedLocked();
                            clearPreSecondFactorTokensLocked();
                            commitHarvestedLocked(fullHarvested);
                            lastMasterTokenUpgraded = false;
                            updatedAtEpochMs = wallClockMs.getAsLong();
                            state = State.AUTHENTICATED;
                            return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                        }
                    }
                    commitContinuationAndCheckClosed(contHarvested);
                    throw new AuthException(
                            AuthErrorCode.SERVER_ERROR, null, null, status,
                            "Unexpected non-final BuddyML response");
                }
            } finally {
                BridgeCodecSupport.wipe(bodyBytes);
                if (refreshedChallenge != null) {
                    refreshedChallenge.close();
                }
            }
        }
    }

    private AuthOutcome.Authenticated submitValidateCode(
            char[] code, SecondFactorInvocation inv, RequestSnapshot s) throws IOException {
        try (AnisettePair anisette = fetchAnisettePair(s)) {
            lastPhase = DiagnosticPhase.TWO_FACTOR_SUBMIT;
            lastSubmitMode = "validateCode";
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("security-code", List.of(new String(code)));
            headers.put("Accept", List.of("*/*"));

            String method;
            String contentType;
            byte[] bodyBytes = null;
            if (s.idmsDataUtf8 != null && s.idmsDataUtf8.length > 0) {
                method = "POST";
                contentType = "text/x-xml-plist";
                LinkedHashMap<String, Object> root = new LinkedHashMap<>();
                root.put("Header", new LinkedHashMap<String, Object>());
                LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
                reqDict.put("idmsdata", AppleGsaResponseHarvester.decodeStrictHeaderAscii(
                        s.idmsDataUtf8, "X-Apple-I-IdMS-Data"));
                root.put("Request", reqDict);
                bodyBytes = BoundedXmlPlistParser.encodeXmlPlist(
                        root,
                        AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                        AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                        AppleGsaProtocolSupport.MAX_PLIST_NODES);
            } else {
                method = "GET";
                contentType = null;
            }

            lastAkAction = "none";
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    method, inv.targetUri(), AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, contentType, bodyBytes, AppleGsaProtocolSupport.MAX_PLIST_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 AppleGsaResponseHarvester.HarvestedData contHarvested =
                         new AppleGsaResponseHarvester.HarvestedData();
                 AppleGsaResponseHarvester.HarvestedData fullHarvested =
                         new AppleGsaResponseHarvester.HarvestedData()) {
                int status = resp.statusCode();
                lastAkAction = AppleGsaProtocolSupport.normalizeAkAction(
                        resp.firstHeader("X-Apple-AK-Action"));
                AppleGsaResponseHarvester.harvestContinuationHeadersOnlyInto(resp, contHarvested);
                if (status == 503) {
                    commitContinuationAndCheckClosed(contHarvested);
                    throw new AuthException(
                            AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                            "HSA2 validation server requested backoff");
                }
                if (resp.bodyLength() > 0) {
                    Object parsed;
                    try {
                        parsed = parsePlistBody(resp);
                    } catch (IOException parseFailure) {
                        commitContinuationAndCheckClosed(contHarvested);
                        if (status < 200 || status >= 300) {
                            throw new AuthException(
                                    AuthErrorCode.SERVER_ERROR, null, null, status,
                                    "Trusted-device code validation failed with HTTP " + status);
                        }
                        throw parseFailure;
                    }
                    try {
                        if (!(parsed instanceof Map<?, ?> rootMap)) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                    "Unexpected non-dictionary validateCode plist response");
                        }
                        Object rawResp = rootMap.get("Response");
                        Map<?, ?> respMap;
                        if (rawResp == null) {
                            respMap = rootMap;
                        } else if (rawResp instanceof Map<?, ?> rm) {
                            respMap = rm;
                        } else {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, status,
                                    "Unexpected non-dictionary Response in validateCode plist");
                        }
                        try {
                            AppleGsaProtocolSupport.inspectNonRetryStatus(respMap, status);
                        } catch (AuthException statusErr) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw statusErr;
                        }
                        if (status >= 200 && status < 300) {
                            try {
                                AppleGsaResponseHarvester.harvestSecondaryAuthBodyInto(respMap, fullHarvested);
                            } catch (AuthException harvestErr) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw harvestErr;
                            }
                        }
                    } finally {
                        BoundedXmlPlistParser.wipeDecodedGraph(parsed);
                    }
                }
                if (status < 200 || status >= 300) {
                    commitContinuationAndCheckClosed(contHarvested);
                    throw new AuthException(
                            AuthErrorCode.SERVER_ERROR, null, null, status,
                            "Trusted-device code validation failed with HTTP " + status);
                }

                // Direct post-2FA HTTP response header harvesting (NO SRP complete re-run).
                AppleGsaResponseHarvester.harvestResponseHeadersInto(resp, fullHarvested);
                synchronized (stateLock) {
                    requireNotClosedLocked();
                    clearPreSecondFactorTokensLocked();
                    commitHarvestedLocked(fullHarvested);
                    lastMasterTokenUpgraded = fullHarvested.masterTokenUpgraded;
                    updatedAtEpochMs = wallClockMs.getAsLong();
                    state = State.AUTHENTICATED;
                    return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                }
            } finally {
                BridgeCodecSupport.wipe(bodyBytes);
            }
        }
    }

    void requestSmsCode(int phoneNumberId) throws IOException {
        if (phoneNumberId < 0) {
            throw new IllegalArgumentException("Invalid phoneNumberId");
        }
        SecondFactorInvocation inv = acquireSecondFactorSnapshotLocked(DiagnosticPhase.SMS_REQUEST, null);
        String json = "{\"phoneNumber\":{\"id\":" + phoneNumberId + "},\"mode\":\"sms\"}";
        byte[] bodyBytes = json.getBytes(StandardCharsets.UTF_8);
        try (RequestSnapshot s = inv.snapshot()) {
            executeJsonSecondFactorCall(
                    DiagnosticPhase.SMS_REQUEST,
                    s,
                    "PUT",
                    AppleGsaHttpClient.DEFAULT_SMS_REQUEST_URI,
                    "application/json",
                    bodyBytes,
                    false,
                    "SMS challenge server requested backoff",
                    "SMS code request failed with HTTP ");
        } finally {
            BridgeCodecSupport.wipe(bodyBytes);
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    AuthOutcome.Authenticated submitSmsCode(int phoneNumberId, char[] code) throws IOException {
        if (phoneNumberId < 0) {
            throw new IllegalArgumentException("Invalid phoneNumberId");
        }
        AppleGsaProtocolSupport.validateSixDigitCode(code);
        SecondFactorInvocation inv = acquireSecondFactorSnapshotLocked(DiagnosticPhase.SMS_SUBMIT, null);
        byte[] bodyBytes = null;
        try (RequestSnapshot s = inv.snapshot()) {
            try (BoundedXmlPlistParser.WipeableByteBuffer buf =
                         new BoundedXmlPlistParser.WipeableByteBuffer(128, 256)) {
                buf.writeAscii("{\"phoneNumber\":{\"id\":");
                buf.writeAscii(Integer.toString(phoneNumberId));
                buf.writeAscii("},\"securityCode\":{\"code\":\"");
                for (int i = 0; i < 6; i++) {
                    buf.write(code[i]);
                }
                buf.writeAscii("\"},\"mode\":\"sms\"}");
                bodyBytes = buf.toExactByteArrayAndWipe();
            }
            return executeJsonSecondFactorCall(
                    DiagnosticPhase.SMS_SUBMIT,
                    s,
                    "POST",
                    AppleGsaHttpClient.DEFAULT_SMS_SUBMIT_URI,
                    "application/json",
                    bodyBytes,
                    true,
                    "SMS verification server requested backoff",
                    "SMS code verification failed with HTTP ");
        } finally {
            BridgeCodecSupport.wipe(bodyBytes);
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Step 3: GSA o="apptokens" Minting (e.g. com.apple.gs.pb.auth)
    // -------------------------------------------------------------------------

    AppleAccountVaultCodec.SanitizedStatus fetchAppTokens(List<String> appIds) throws IOException {
        if (appIds == null || appIds.isEmpty() || appIds.size() > MAX_APP_IDS_PER_REQUEST) {
            throw new IllegalArgumentException("Invalid appIds list for apptokens");
        }
        List<String> validatedAppIds = new ArrayList<>(appIds.size());
        for (int i = 0; i < appIds.size(); i++) {
            String app = appIds.get(i);
            if (app == null || app.isEmpty() || app.length() > AppleAccountVaultCodec.MAX_TOKEN_NAME_LEN
                    || BridgeCodecSupport.hasControlChar(app)) {
                throw new IllegalArgumentException("Invalid appId in apptokens request");
            }
            validatedAppIds.add(app);
        }

        RequestSnapshot snap;
        synchronized (stateLock) {
            requireStateLocked(State.AUTHENTICATED);
            requireNotInFlightLocked();
            lastPhase = DiagnosticPhase.IDLE;
            if (altDsidUtf8 == null || altDsidUtf8.length == 0
                    || gsIdmsTokenUtf8 == null || gsIdmsTokenUtf8.length == 0
                    || sessionKeySk == null || sessionKeySk.length != AppleGsaSrpClient.SESSION_KEY_LEN
                    || sessionCookieC == null || sessionCookieC.length == 0) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Missing authenticated GSA session prerequisites for apptokens");
            }
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        byte[] checksum = null;
        try (RequestSnapshot s = snap;
             AppleGsaResponseHarvester.HarvestedData harvested =
                     new AppleGsaResponseHarvester.HarvestedData()) {
            if (s.urlBag == null) {
                lastPhase = DiagnosticPhase.URL_BAG;
                s.urlBag = AppleGsaHttpClient.fetchUrlBag(
                        transport, s.altDsidUtf8, null,
                        companionClientInfo, s.localDeviceUuidUtf8, locale, timeZone);
                s.urlBagUpdated = true;
                checkNotClosed();
            }

            try {
                checksum = AppleGsaSrpClient.computeAppTokensChecksum(
                        s.sessionKeySk, s.altDsidUtf8, validatedAppIds);
            } catch (GeneralSecurityException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "Failed to compute apptokens checksum",
                        cryptoFailure);
            }

            int urlSwitchRetries = 0;
            int anisetteRetries = 0;
            for (int attempt = 0; attempt < 3; attempt++) {
                URI gsUri = s.urlBag.gsServiceUrl();
                byte[] etBytes = null;
                byte[] etPlain = null;
                Object parsedEt = null;
                RetryDirective retry = null;
                boolean completed = false;
                try (AnisettePair anisette = fetchAnisettePair(s)) {
                    Map<String, Object> cpd = buildCpd(s, anisette);
                    LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
                    reqDict.put("o", "apptokens");
                    reqDict.put("u", new String(s.altDsidUtf8, StandardCharsets.UTF_8));
                    reqDict.put("app", validatedAppIds);
                    reqDict.put("t", new String(s.gsIdmsTokenUtf8, StandardCharsets.UTF_8));
                    reqDict.put("c", s.sessionCookieIsString
                            ? new String(s.sessionCookieC, StandardCharsets.UTF_8)
                            : s.sessionCookieC.clone());
                    reqDict.put("checksum", checksum.clone());
                    reqDict.put("cpd", cpd);

                    Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, false);
                    lastPhase = DiagnosticPhase.APP_TOKENS_HTTP;
                    try (AppleGsaHttpClient.HttpResponse resp = postGsaPlist(gsUri, headers, reqDict)) {
                        checkNotClosed();
                        lastPhase = DiagnosticPhase.APP_TOKENS_PARSE;
                        Object parsedResp = parseGsaPlistResponse(
                                resp, "gsAppTokens", "GSA apptokens server requested backoff");
                        try {
                            Map<?, ?> respMap = AppleGsaProtocolSupport.requireResponseDict(parsedResp);
                            retry = inspectStatusAndMaybeRetry(respMap, resp.statusCode(), false, s);
                            if (retry == null) {
                                Object rawEt = respMap.get("et");
                                if (!(rawEt instanceof byte[] etRaw)
                                        || etRaw.length < AppleGsaSrpClient.MIN_ET_BYTES) {
                                    throw new AuthException(
                                            AuthErrorCode.PROTOCOL_ERROR, null, null, resp.statusCode(),
                                            "Missing or invalid et payload in apptokens response");
                                }
                                etBytes = etRaw.clone();
                            }
                        } finally {
                            BoundedXmlPlistParser.wipeDecodedGraph(parsedResp);
                        }

                        if (retry == null) {
                            try {
                                etPlain = AppleGsaSrpClient.decryptAppTokensEt(s.sessionKeySk, etBytes);
                            } catch (GeneralSecurityException cryptoFailure) {
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR,
                                        "Failed to decrypt apptokens et payload",
                                        cryptoFailure);
                            }

                            parsedEt = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                                    etPlain,
                                    AppleGsaSrpClient.MAX_ET_BYTES,
                                    AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                                    2048);
                            if (!(parsedEt instanceof Map<?, ?> etMap)) {
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                        "Decrypted apptokens payload is not a dictionary");
                            }
                            Object rawTokens = etMap.get("t");
                            if (!(rawTokens instanceof Map<?, ?> tokensMap)) {
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                        "Decrypted apptokens payload missing token map");
                            }
                            AppleGsaResponseHarvester.harvestAppTokenExtras(etMap, resp, harvested);
                            AppleGsaResponseHarvester.mergePlistTokenMapInto(tokensMap, harvested);
                            completed = true;
                        }
                    }
                } finally {
                    BridgeCodecSupport.wipe(etBytes);
                    BridgeCodecSupport.wipe(etPlain);
                    BoundedXmlPlistParser.wipeDecodedGraph(parsedEt);
                }

                if (completed) {
                    synchronized (stateLock) {
                        requireNotClosedLocked();
                        if (s.urlBagUpdated) {
                            this.urlBag = s.urlBag;
                        }
                        if (s.clockOffsetUpdated) {
                            this.serverClockOffsetMs = s.serverClockOffsetMs;
                        }
                        commitHarvestedLocked(harvested);
                        updatedAtEpochMs = wallClockMs.getAsLong();
                        return sanitizedStatusLocked();
                    }
                }
                if (retry != null && retry.kind == RetryKind.URL_SWITCH) {
                    if (++urlSwitchRetries > 1) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, 435,
                                "GSA URL switch retry limit exceeded");
                    }
                    checkNotClosed();
                    lastPhase = DiagnosticPhase.URL_BAG;
                    s.urlBag = AppleGsaHttpClient.fetchUrlBag(
                            transport,
                            s.altDsidUtf8,
                            retry.urlSwitchData,
                            companionClientInfo,
                            s.localDeviceUuidUtf8,
                            locale,
                            timeZone);
                    s.urlBagUpdated = true;
                    checkNotClosed();
                    continue;
                }
                if (retry != null && retry.kind == RetryKind.ANISETTE_OR_CLOCK) {
                    if (++anisetteRetries > 1) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, retry.hsc,
                                "GSA Anisette/clock retry limit exceeded");
                    }
                    checkNotClosed();
                    continue;
                }
                throw new AuthException(AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Unexpected apptokens retry state");
            }
            throw new AuthException(AuthErrorCode.SERVER_ERROR, null, null, null,
                    "GSA apptokens retry limit exceeded");
        } finally {
            BridgeCodecSupport.wipe(checksum);
            synchronized (stateLock) {
                if (state != State.CLOSED) {
                    if (snap.urlBagUpdated) {
                        this.urlBag = snap.urlBag;
                    }
                    if (snap.clockOffsetUpdated) {
                        this.serverClockOffsetMs = snap.serverClockOffsetMs;
                    }
                }
                operationInFlight = false;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Vault Export, Sanitized Status & Lifecycle Cleanup
    // -------------------------------------------------------------------------

    boolean hasAppTokensSessionKeys() {
        synchronized (stateLock) {
            return state == State.AUTHENTICATED
                    && altDsidUtf8 != null && altDsidUtf8.length > 0
                    && gsIdmsTokenUtf8 != null && gsIdmsTokenUtf8.length > 0
                    && sessionKeySk != null && sessionKeySk.length == AppleGsaSrpClient.SESSION_KEY_LEN
                    && sessionCookieC != null && sessionCookieC.length > 0;
        }
    }

    boolean lastMasterTokenUpgraded() {
        return lastMasterTokenUpgraded;
    }

    boolean sessionCookieIsBinary() {
        synchronized (stateLock) {
            return sessionCookieC != null && sessionCookieC.length > 0 && !sessionCookieIsString;
        }
    }

    boolean hasDsid() {
        synchronized (stateLock) {
            return dsidUtf8 != null && dsidUtf8.length > 0;
        }
    }

    boolean hasStorefront() {
        synchronized (stateLock) {
            return storefrontUtf8 != null && storefrontUtf8.length > 0;
        }
    }

    AppleAccountVaultCodec.SanitizedStatus sanitizedStatus() {
        synchronized (stateLock) {
            return sanitizedStatusLocked();
        }
    }

    private AppleAccountVaultCodec.SanitizedStatus sanitizedStatusLocked() {
        if (state == State.CLOSED) {
            return AppleAccountVaultCodec.SanitizedStatus.signedOut();
        }
        boolean signedIn = state == State.AUTHENTICATED
                && altDsidUtf8 != null && altDsidUtf8.length > 0
                && gsIdmsTokenUtf8 != null && gsIdmsTokenUtf8.length > 0;
        TreeSet<String> sortedNames = new TreeSet<>(serviceTokens.keySet());
        return new AppleAccountVaultCodec.SanitizedStatus(
                signedIn,
                authType,
                anisetteMode.name(),
                updatedAtEpochMs,
                (petTokenUtf8 != null && petTokenUtf8.length > 0)
                        || serviceTokens.containsKey(AppleAccountVaultCodec.TOKEN_PET),
                serviceTokens.containsKey(AppleAccountVaultCodec.TOKEN_PLT),
                serviceTokens.containsKey(AppleAccountVaultCodec.TOKEN_IDMSDATA),
                serviceTokens.containsKey(AppleAccountVaultCodec.TOKEN_PASSBOOK_AUTH),
                new ArrayList<>(sortedNames));
    }

    AppleAccountVaultCodec.VaultRecord exportVaultRecord(String companionAnisetteUrl) {
        synchronized (stateLock) {
            requireStateLocked(State.AUTHENTICATED);
            byte[] companionUrlBytes = null;
            try {
                if (companionAnisetteUrl != null && !companionAnisetteUrl.isEmpty()) {
                    companionUrlBytes = companionAnisetteUrl.getBytes(StandardCharsets.UTF_8);
                }
                return new AppleAccountVaultCodec.VaultRecord(
                        AppleAccountVaultCodec.SCHEMA_VERSION,
                        updatedAtEpochMs,
                        anisetteMode.name(),
                        authType,
                        sessionCookieIsString,
                        appleIdUtf8,
                        altDsidUtf8,
                        dsidUtf8,
                        gsIdmsTokenUtf8,
                        sessionKeySk,
                        encryptedSessionKey,
                        sessionCookieC,
                        petTokenUtf8,
                        hbTokenUtf8,
                        shortLivedTokenUtf8,
                        continuationKeyUtf8,
                        passwordResetKeyUtf8,
                        idmsDataUtf8,
                        localDeviceUuidUtf8,
                        companionUrlBytes,
                        serviceTokens,
                        storefrontUtf8);
            } finally {
                BridgeCodecSupport.wipe(companionUrlBytes);
            }
        }
    }

    void destroy() {
        synchronized (stateLock) {
            state = State.CLOSED;
            urlBag = null;
            serverClockOffsetMs = 0L;
            clearSessionTokensOnlyLocked();
            BridgeCodecSupport.wipe(localDeviceUuidUtf8);
            BridgeCodecSupport.wipe(localUserUuidHashUpperHexUtf8);
            if (watchDevice != null) {
                watchDevice.destroy();
            }
        }
    }

    @Override
    public void close() {
        destroy();
    }

    @Override
    public String toString() {
        State currentState;
        int tokenCount;
        synchronized (stateLock) {
            currentState = state;
            tokenCount = serviceTokens.size();
        }
        return "AppleGsaAuthSession[state=" + currentState + ", mode=" + anisetteMode
                + ", serviceTokens=" + tokenCount + ", secrets withheld]";
    }

    // -------------------------------------------------------------------------
    // Internal Snapshot, Commit, Anisette, Header, and Status Helpers
    // -------------------------------------------------------------------------

    private RequestSnapshot captureSnapshotLocked() {
        byte[] cLocalUuid = null;
        byte[] cLocalLu = null;
        WatchAccountsInfoCodec.WatchAkDevice cWatch = null;
        byte[] cAltDsid = null;
        byte[] cGsIdms = null;
        byte[] cSk = null;
        byte[] cCookie = null;
        byte[] cIdmsData = null;
        LinkedHashMap<String, AppleGsaResponseHarvester.ContinuationHeader> cCont = new LinkedHashMap<>();
        AppleGsaBuddyMlParser.PinViewChallenge cBuddyMl = null;
        boolean ok = false;
        try {
            cLocalUuid = localDeviceUuidUtf8.clone();
            cLocalLu = localUserUuidHashUpperHexUtf8.clone();
            cWatch = watchDevice == null ? null : watchDevice.copy();
            cAltDsid = altDsidUtf8 == null ? null : altDsidUtf8.clone();
            cGsIdms = gsIdmsTokenUtf8 == null ? null : gsIdmsTokenUtf8.clone();
            cSk = sessionKeySk == null ? null : sessionKeySk.clone();
            cCookie = sessionCookieC == null ? null : sessionCookieC.clone();
            cIdmsData = idmsDataUtf8 == null ? null : idmsDataUtf8.clone();
            for (Map.Entry<String, AppleGsaResponseHarvester.ContinuationHeader> entry :
                    continuationHeaders.entrySet()) {
                cCont.put(entry.getKey(), entry.getValue().copy());
            }
            cBuddyMl = activeBuddyMlChallenge == null ? null : activeBuddyMlChallenge.copy();
            RequestSnapshot snap = new RequestSnapshot(
                    cLocalUuid,
                    cLocalLu,
                    cWatch,
                    cAltDsid,
                    cGsIdms,
                    cSk,
                    cCookie,
                    sessionCookieIsString,
                    cIdmsData,
                    cCont,
                    secondaryActionBagKey,
                    cBuddyMl,
                    urlBag,
                    serverClockOffsetMs);
            ok = true;
            return snap;
        } finally {
            if (!ok) {
                BridgeCodecSupport.wipe(cLocalUuid);
                BridgeCodecSupport.wipe(cLocalLu);
                if (cWatch != null) {
                    cWatch.destroy();
                }
                BridgeCodecSupport.wipe(cAltDsid);
                BridgeCodecSupport.wipe(cGsIdms);
                BridgeCodecSupport.wipe(cSk);
                BridgeCodecSupport.wipe(cCookie);
                BridgeCodecSupport.wipe(cIdmsData);
                for (AppleGsaResponseHarvester.ContinuationHeader cont : cCont.values()) {
                    cont.wipeValue();
                }
                cCont.clear();
                if (cBuddyMl != null) {
                    cBuddyMl.close();
                }
            }
        }
    }

    private void commitContinuationAndCheckClosed(AppleGsaResponseHarvester.HarvestedData contHarvested) {
        synchronized (stateLock) {
            requireNotClosedLocked();
            commitContinuationOnlyLocked(contHarvested);
        }
    }

    private void commitContinuationOnlyLocked(AppleGsaResponseHarvester.HarvestedData harvested) {
        if (!harvested.continuationHeaders.isEmpty()) {
            for (Map.Entry<String, AppleGsaResponseHarvester.ContinuationHeader> entry :
                    harvested.continuationHeaders.entrySet()) {
                String lowerKey = entry.getKey();
                AppleGsaResponseHarvester.ContinuationHeader incoming = entry.getValue();
                if (!continuationHeaders.containsKey(lowerKey)
                        && continuationHeaders.size() >= AppleGsaResponseHarvester.MAX_CONTINUATION_HEADERS) {
                    incoming.wipeValue();
                    continue;
                }
                AppleGsaResponseHarvester.ContinuationHeader old = continuationHeaders.put(lowerKey, incoming);
                if (old != null) {
                    old.wipeValue();
                }
            }
            harvested.continuationHeaders.clear();
        }
        if (harvested.idmsDataUtf8 != null) {
            byte[] owned = harvested.idmsDataUtf8;
            harvested.idmsDataUtf8 = null;
            AppleGsaResponseHarvester.replaceBytesField(idmsDataUtf8, owned, v -> idmsDataUtf8 = v);
        }
    }

    private void commitHarvestedLocked(AppleGsaResponseHarvester.HarvestedData harvested)
            throws AuthException {
        int additionalTokens = 0;
        for (String name : harvested.serviceTokens.keySet()) {
            if (!serviceTokens.containsKey(name)) {
                additionalTokens++;
            }
        }
        if (serviceTokens.size() + additionalTokens > AppleAccountVaultCodec.MAX_SERVICE_TOKENS) {
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Service token count exceeds vault limit");
        }

        commitContinuationOnlyLocked(harvested);

        appleIdUtf8 = replaceOptionalBytes(appleIdUtf8, harvested.appleIdUtf8);
        harvested.appleIdUtf8 = null;
        altDsidUtf8 = replaceOptionalBytes(altDsidUtf8, harvested.altDsidUtf8);
        harvested.altDsidUtf8 = null;
        dsidUtf8 = replaceOptionalBytes(dsidUtf8, harvested.dsidUtf8);
        harvested.dsidUtf8 = null;
        gsIdmsTokenUtf8 = replaceOptionalBytes(gsIdmsTokenUtf8, harvested.gsIdmsTokenUtf8);
        harvested.gsIdmsTokenUtf8 = null;
        sessionKeySk = replaceOptionalBytes(sessionKeySk, harvested.sessionKeySk);
        harvested.sessionKeySk = null;
        encryptedSessionKey = replaceOptionalBytes(encryptedSessionKey, harvested.encryptedSessionKey);
        harvested.encryptedSessionKey = null;
        sessionCookieC = replaceOptionalBytes(sessionCookieC, harvested.sessionCookieC);
        harvested.sessionCookieC = null;
        if (harvested.sessionCookieIsString != null) {
            sessionCookieIsString = harvested.sessionCookieIsString.booleanValue();
        }
        petTokenUtf8 = replaceOptionalBytes(petTokenUtf8, harvested.petTokenUtf8);
        harvested.petTokenUtf8 = null;
        hbTokenUtf8 = replaceOptionalBytes(hbTokenUtf8, harvested.hbTokenUtf8);
        harvested.hbTokenUtf8 = null;
        shortLivedTokenUtf8 = replaceOptionalBytes(shortLivedTokenUtf8, harvested.shortLivedTokenUtf8);
        harvested.shortLivedTokenUtf8 = null;
        continuationKeyUtf8 = replaceOptionalBytes(continuationKeyUtf8, harvested.continuationKeyUtf8);
        harvested.continuationKeyUtf8 = null;
        passwordResetKeyUtf8 = replaceOptionalBytes(passwordResetKeyUtf8, harvested.passwordResetKeyUtf8);
        harvested.passwordResetKeyUtf8 = null;
        storefrontUtf8 = replaceOptionalBytes(storefrontUtf8, harvested.storefrontUtf8);
        harvested.storefrontUtf8 = null;
        if (harvested.authType != null) {
            authType = harvested.authType;
        }
        if (!harvested.serviceTokens.isEmpty()) {
            for (Map.Entry<String, AppleAccountVaultCodec.TokenEntry> entry :
                    harvested.serviceTokens.entrySet()) {
                AppleAccountVaultCodec.TokenEntry old = serviceTokens.put(entry.getKey(), entry.getValue());
                if (old != null) {
                    old.destroy();
                }
            }
            harvested.serviceTokens.clear();
        }
    }

    private final class AnisettePair implements AutoCloseable {
        final WatchAnisetteCodec.AnisetteData primary;
        final WatchAnisetteCodec.AnisetteData proxiedWatch;
        final boolean sharedInstance;

        AnisettePair(
                WatchAnisetteCodec.AnisetteData primary,
                WatchAnisetteCodec.AnisetteData proxiedWatch,
                boolean sharedInstance) {
            this.primary = primary;
            this.proxiedWatch = proxiedWatch;
            this.sharedInstance = sharedInstance;
        }

        @Override
        public void close() {
            if (primary != null) {
                primary.destroy();
            }
            if (!sharedInstance && proxiedWatch != null) {
                proxiedWatch.destroy();
            }
        }
    }

    private AnisettePair fetchAnisettePair(RequestSnapshot snap) throws IOException {
        return fetchAnisettePair(snap, true);
    }

    private AnisettePair fetchAnisettePair(
            RequestSnapshot snap, boolean includeProxiedWatch) throws IOException {
        if (anisetteMode == AnisetteMode.WATCH_DIRECT) {
            lastPhase = DiagnosticPhase.WATCH_ANISETTE;
            WatchAnisetteCodec.AnisetteData watchData = watchAnisetteSource.fetchFresh();
            if (watchData == null || watchData.isDestroyed()) {
                throw new IOException("Watch Anisette source returned empty data");
            }
            try {
                AppleGsaProtocolSupport.validateAnisetteHeaderBytes(watchData);
            } catch (IOException | RuntimeException invalid) {
                watchData.destroy();
                throw invalid;
            }
            WatchAnisetteCodec.AnisetteData proxied =
                    (includeProxiedWatch && snap.watchDevice != null) ? watchData : null;
            AnisettePair pair = new AnisettePair(watchData, proxied, proxied != null);
            try {
                checkNotClosed();
                return pair;
            } catch (RuntimeException closed) {
                pair.close();
                throw closed;
            }
        }
        lastPhase = DiagnosticPhase.COMPANION_ANISETTE;
        WatchAnisetteCodec.AnisetteData companionData = companionAnisetteSource.fetchFresh();
        if (companionData == null || companionData.isDestroyed()) {
            throw new IOException("Companion Anisette source returned empty data");
        }
        try {
            AppleGsaProtocolSupport.validateAnisetteHeaderBytes(companionData);
        } catch (IOException | RuntimeException invalid) {
            companionData.destroy();
            throw invalid;
        }
        WatchAnisetteCodec.AnisetteData watchData = null;
        if (includeProxiedWatch && snap.watchDevice != null && watchAnisetteSource != null) {
            try {
                lastPhase = DiagnosticPhase.WATCH_ANISETTE;
                watchData = watchAnisetteSource.fetchFresh();
                if (watchData != null) {
                    if (watchData.isDestroyed()) {
                        throw new IOException("Watch Anisette source returned destroyed data");
                    }
                    AppleGsaProtocolSupport.validateAnisetteHeaderBytes(watchData);
                }
            } catch (IOException | RuntimeException failure) {
                if (watchData != null) {
                    watchData.destroy();
                }
                companionData.destroy();
                throw failure;
            }
        }
        AnisettePair pair = new AnisettePair(companionData, watchData, false);
        try {
            checkNotClosed();
            return pair;
        } catch (RuntimeException closed) {
            pair.close();
            throw closed;
        }
    }

    private Map<String, List<String>> buildAuthKitHeaders(
            RequestSnapshot snap,
            AnisettePair anisette,
            boolean includeIdentityAndContinuation) throws AuthException {
        return AppleGsaProtocolSupport.buildAuthKitHeaders(
                snap.localDeviceUuidUtf8,
                snap.localUserUuidHashUpperHexUtf8,
                anisette.proxiedWatch != null ? snap.watchDevice : null,
                snap.altDsidUtf8,
                snap.gsIdmsTokenUtf8,
                snap.idmsDataUtf8,
                snap.continuationHeaders,
                anisette.primary,
                anisette.proxiedWatch,
                companionClientInfo,
                locale,
                timeZone,
                wallClockMs.getAsLong() + snap.serverClockOffsetMs,
                includeIdentityAndContinuation);
    }

    private Map<String, Object> buildCpd(RequestSnapshot snap, AnisettePair anisette)
            throws AuthException {
        return AppleGsaProtocolSupport.buildCpd(
                snap.localDeviceUuidUtf8,
                snap.localUserUuidHashUpperHexUtf8,
                anisette.proxiedWatch != null ? snap.watchDevice : null,
                anisette.primary,
                anisette.proxiedWatch,
                companionClientInfo,
                locale,
                timeZone,
                wallClockMs.getAsLong() + snap.serverClockOffsetMs);
    }

    private AppleGsaHttpClient.HttpResponse postGsaPlist(
            URI uri,
            Map<String, List<String>> headers,
            Map<String, Object> requestDict) throws IOException {
        LinkedHashMap<String, Object> headerDict = new LinkedHashMap<>();
        headerDict.put("Version", "1.0.1");
        LinkedHashMap<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("Header", headerDict);
        envelope.put("Request", requestDict);

        byte[] bodyBytes = null;
        try {
            bodyBytes = BoundedXmlPlistParser.encodeXmlPlist(
                    envelope,
                    AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                    AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                    AppleGsaProtocolSupport.MAX_PLIST_NODES);
            headers.put("Accept", List.of("*/*"));
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "POST", uri, AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, "text/x-xml-plist", bodyBytes, AppleGsaProtocolSupport.MAX_PLIST_BYTES)) {
                return transport.execute(req);
            }
        } finally {
            BridgeCodecSupport.wipe(bodyBytes);
            BoundedXmlPlistParser.wipeDecodedGraph(requestDict);
        }
    }

    private RetryDirective inspectStatusAndMaybeRetry(
            Map<?, ?> respMap, int httpStatus, boolean allowHsc409, RequestSnapshot snap)
            throws AuthException {
        Map<?, ?> statusSource = AppleGsaProtocolSupport.resolveStatusSource(respMap, httpStatus);
        Integer hscObj = AppleGsaResponseHarvester.extractExactInt(statusSource.get("hsc"));
        Long ecObj = AppleGsaResponseHarvester.parseFlexibleIntegralLong(statusSource.get("ec"));
        Long secObj = AppleGsaResponseHarvester.parseFlexibleIntegralLong(statusSource.get("sec"));

        if (hscObj != null) {
            int hsc = hscObj.intValue();
            if (hsc == 435) {
                String switchData = statusSource.get("X-Apple-I-Data") instanceof String s ? s : null;
                return RetryDirective.urlSwitch(switchData);
            }
            if (hsc == 436) {
                return RetryDirective.anisetteOrClock(436);
            }
            if (hsc == 443) {
                Long offset = AppleGsaProtocolSupport.computeServerClockOffsetMs(
                        statusSource.get("st"), wallClockMs.getAsLong());
                if (offset != null) {
                    snap.serverClockOffsetMs = offset.longValue();
                    snap.clockOffsetUpdated = true;
                }
                return RetryDirective.anisetteOrClock(443);
            }
        }
        AppleGsaProtocolSupport.checkTerminalStatusErrors(hscObj, ecObj, secObj, httpStatus, allowHsc409);
        return null;
    }

    private URI resolveTrustedDeviceTriggerUriLocked() throws AuthException {
        if (urlBag != null) {
            if (secondaryActionBagKey != null && !"secondaryAuth".equals(secondaryActionBagKey)) {
                if (urlBag.wasKeyRejected(secondaryActionBagKey)) {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Blocked non-Apple URL for secondary auth bag key");
                }
                if (!"trustedDeviceSecondaryAuth".equals(secondaryActionBagKey)) {
                    URI custom = urlBag.resolveKey(secondaryActionBagKey);
                    if (custom != null) {
                        return custom;
                    }
                }
            }
            if (urlBag.wasKeyRejected("trustedDeviceSecondaryAuth")) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Blocked non-Apple URL for trustedDeviceSecondaryAuth bag key");
            }
            URI trusted = urlBag.resolveKey("trustedDeviceSecondaryAuth");
            if (trusted != null) {
                return trusted;
            }
        }
        return AppleGsaHttpClient.DEFAULT_TRUSTED_DEVICES_URI;
    }

    private Object parseGsaPlistResponse(
            AppleGsaHttpClient.HttpResponse resp,
            String endpointTag,
            String backoffMessage) throws IOException {
        int status = resp.statusCode();
        if (status == 503 && resp.bodyLength() == 0) {
            throw new AuthException(
                    AuthErrorCode.SERVER_BACKOFF, null, null, 503, backoffMessage);
        }
        try {
            return parsePlistBody(resp);
        } catch (IOException parseFailure) {
            if (status == 503) {
                throw new AuthException(
                        AuthErrorCode.SERVER_BACKOFF, null, null, 503, backoffMessage);
            }
            if (status != 200) {
                throw new AppleGsaHttpClient.HttpStatusException(status, endpointTag);
            }
            throw parseFailure;
        }
    }

    private Object parsePlistBody(AppleGsaHttpClient.HttpResponse resp) throws IOException {
        byte[] body = resp.body();
        try {
            return BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    body,
                    AppleGsaProtocolSupport.MAX_PLIST_BYTES,
                    AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                    AppleGsaProtocolSupport.MAX_PLIST_NODES);
        } finally {
            BridgeCodecSupport.wipe(body);
        }
    }

    private static byte[] replaceOptionalBytes(byte[] current, byte[] incoming) {
        if (incoming == null) {
            return current;
        }
        BridgeCodecSupport.wipe(current);
        return incoming;
    }

    private static byte[] wipeAndNull(byte[] current) {
        BridgeCodecSupport.wipe(current);
        return null;
    }

    private void clearBuddyMlChallengeLocked() {
        if (activeBuddyMlChallenge != null) {
            activeBuddyMlChallenge.close();
            activeBuddyMlChallenge = null;
        }
    }

    private void clearPreSecondFactorTokensLocked() {
        clearBuddyMlChallengeLocked();
        petTokenUtf8 = wipeAndNull(petTokenUtf8);
        for (AppleAccountVaultCodec.TokenEntry entry : serviceTokens.values()) {
            entry.destroy();
        }
        serviceTokens.clear();
    }

    private void clearSessionTokensOnlyLocked() {
        clearBuddyMlChallengeLocked();
        lastTrustedChallengeKind = "none";
        lastSubmitMode = "direct";
        lastAkAction = "none";
        secondaryActionBagKey = null;
        secondaryActionDiagTag = null;
        authType = null;
        updatedAtEpochMs = 0L;
        sessionCookieIsString = false;
        lastMasterTokenUpgraded = false;
        appleIdUtf8 = wipeAndNull(appleIdUtf8);
        altDsidUtf8 = wipeAndNull(altDsidUtf8);
        dsidUtf8 = wipeAndNull(dsidUtf8);
        gsIdmsTokenUtf8 = wipeAndNull(gsIdmsTokenUtf8);
        sessionKeySk = wipeAndNull(sessionKeySk);
        encryptedSessionKey = wipeAndNull(encryptedSessionKey);
        sessionCookieC = wipeAndNull(sessionCookieC);
        petTokenUtf8 = wipeAndNull(petTokenUtf8);
        hbTokenUtf8 = wipeAndNull(hbTokenUtf8);
        shortLivedTokenUtf8 = wipeAndNull(shortLivedTokenUtf8);
        continuationKeyUtf8 = wipeAndNull(continuationKeyUtf8);
        passwordResetKeyUtf8 = wipeAndNull(passwordResetKeyUtf8);
        idmsDataUtf8 = wipeAndNull(idmsDataUtf8);
        storefrontUtf8 = wipeAndNull(storefrontUtf8);
        for (AppleAccountVaultCodec.TokenEntry entry : serviceTokens.values()) {
            entry.destroy();
        }
        serviceTokens.clear();
        for (AppleGsaResponseHarvester.ContinuationHeader cont : continuationHeaders.values()) {
            cont.wipeValue();
        }
        continuationHeaders.clear();
    }

    private void checkNotClosed() {
        synchronized (stateLock) {
            requireNotClosedLocked();
        }
    }

    private void requireNotClosedLocked() {
        if (state == State.CLOSED) {
            throw new IllegalStateException("AppleGsaAuthSession is closed");
        }
    }

    private void requireStateLocked(State expected) {
        requireNotClosedLocked();
        if (state != expected) {
            throw new IllegalStateException("Expected session state " + expected + " but was " + state);
        }
    }

    private void requireNotInFlightLocked() {
        if (operationInFlight) {
            throw new IllegalStateException("Another AppleGsaAuthSession operation is already in progress");
        }
    }
}
