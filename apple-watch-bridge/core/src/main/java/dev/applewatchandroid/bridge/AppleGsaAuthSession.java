package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
 * {@code o="apptokens"} minting. Zero secrets or PII appear in logs, exceptions, or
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
    private static final int MAX_PLIST_BYTES = 512 * 1024;
    private static final int MAX_JSON_BYTES = 64 * 1024;
    private static final int MAX_PLIST_DEPTH = 16;
    private static final int MAX_PLIST_NODES = 4096;
    private static final int MAX_CONTINUATION_HEADERS = 16;
    private static final int MAX_APP_IDS_PER_REQUEST = 32;
    private static final int MAX_HEADER_NAME_LEN = 128;
    private static final long MAX_CLOCK_OFFSET_MS = 10L * 365L * 24L * 3600L * 1000L;

    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();
    private static final DateTimeFormatter APPLE_CLIENT_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    enum AnisetteMode {
        WATCH_DIRECT,
        COMPANION_PROXIED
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
            obfuscatedNumber = sanitizeDisplayText(obfuscatedNumber, 64);
            pushMode = sanitizeTokenLabel(pushMode, 32);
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
                    || !isPrintableAsciiHeaderBytes(localDeviceUuidUtf8)) {
                throw new IllegalArgumentException("localDeviceUuidUtf8 must be non-empty printable ASCII");
            }
            if (watchDevice != null) {
                if (watchDevice.isDestroyed()) {
                    throw new IllegalArgumentException("watchDevice is destroyed");
                }
                validateWatchDeviceHeaderFields(watchDevice);
            }
            String safeClientInfo = sanitizeHeaderText(
                    companionClientInfo == null || companionClientInfo.isEmpty()
                            ? DEFAULT_COMPANION_CLIENT_INFO
                            : companionClientInfo,
                    512);
            String safeLocale = sanitizeHeaderText(
                    locale == null || locale.isEmpty() ? DEFAULT_LOCALE : locale, 64);
            String safeTimeZone = sanitizeHeaderText(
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
                    wipe(uuidCopy);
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
            wipe(localDeviceUuidUtf8);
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
                        && !isPrintableAsciiHeaderBytes(clientInfo)) {
                    throw new IllegalArgumentException(
                            "watchDevice serverFriendlyDescription contains invalid HTTP header bytes");
                }
                if (deviceId != null && deviceId.length > 0
                        && !isPrintableAsciiHeaderBytes(deviceId)) {
                    throw new IllegalArgumentException(
                            "watchDevice uniqueDeviceIdentifier contains invalid HTTP header bytes");
                }
            } finally {
                wipe(clientInfo);
                wipe(deviceId);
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
    private boolean operationInFlight;
    private AppleGsaHttpClient.UrlBag urlBag;
    private long serverClockOffsetMs;
    private String secondaryActionBagKey;
    private String authType;
    private long updatedAtEpochMs;
    private boolean sessionCookieIsString;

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

    private final Map<String, AppleAccountVaultCodec.TokenEntry> serviceTokens = new LinkedHashMap<>();
    private final Map<String, ContinuationHeader> continuationHeaders = new LinkedHashMap<>();

    private record ContinuationHeader(String originalName, byte[] valueUtf8) {
        ContinuationHeader copy() {
            return new ContinuationHeader(originalName, valueUtf8.clone());
        }

        void wipeValue() {
            Arrays.fill(valueUtf8, (byte) 0);
        }
    }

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
        final Map<String, ContinuationHeader> continuationHeaders;
        final String secondaryActionBagKey;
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
                Map<String, ContinuationHeader> continuationHeaders,
                String secondaryActionBagKey,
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
            this.urlBag = urlBag;
            this.serverClockOffsetMs = serverClockOffsetMs;
        }

        @Override
        public void close() {
            wipe(localDeviceUuidUtf8);
            wipe(localUserUuidHashUpperHexUtf8);
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            wipe(altDsidUtf8);
            wipe(gsIdmsTokenUtf8);
            wipe(sessionKeySk);
            wipe(sessionCookieC);
            wipe(idmsDataUtf8);
            for (ContinuationHeader cont : continuationHeaders.values()) {
                cont.wipeValue();
            }
            continuationHeaders.clear();
        }
    }

    /**
     * Off-lock wipeable staging bundle for parsed {@code spd} payloads, {@code apptokens} payloads,
     * and harvested HTTP response headers. Committed atomically under {@code stateLock} only if the
     * session has not been closed and all validation checks succeed.
     */
    private static final class HarvestedData implements AutoCloseable {
        byte[] appleIdUtf8;
        byte[] altDsidUtf8;
        byte[] dsidUtf8;
        byte[] gsIdmsTokenUtf8;
        byte[] sessionKeySk;
        byte[] encryptedSessionKey;
        byte[] sessionCookieC;
        Boolean sessionCookieIsString;
        byte[] petTokenUtf8;
        byte[] hbTokenUtf8;
        byte[] shortLivedTokenUtf8;
        byte[] continuationKeyUtf8;
        byte[] passwordResetKeyUtf8;
        byte[] idmsDataUtf8;
        String authType;
        final Map<String, AppleAccountVaultCodec.TokenEntry> serviceTokens = new LinkedHashMap<>();
        final Map<String, ContinuationHeader> continuationHeaders = new LinkedHashMap<>();

        @Override
        public void close() {
            wipe(appleIdUtf8);
            appleIdUtf8 = null;
            wipe(altDsidUtf8);
            altDsidUtf8 = null;
            wipe(dsidUtf8);
            dsidUtf8 = null;
            wipe(gsIdmsTokenUtf8);
            gsIdmsTokenUtf8 = null;
            wipe(sessionKeySk);
            sessionKeySk = null;
            wipe(encryptedSessionKey);
            encryptedSessionKey = null;
            wipe(sessionCookieC);
            sessionCookieC = null;
            wipe(petTokenUtf8);
            petTokenUtf8 = null;
            wipe(hbTokenUtf8);
            hbTokenUtf8 = null;
            wipe(shortLivedTokenUtf8);
            shortLivedTokenUtf8 = null;
            wipe(continuationKeyUtf8);
            continuationKeyUtf8 = null;
            wipe(passwordResetKeyUtf8);
            passwordResetKeyUtf8 = null;
            wipe(idmsDataUtf8);
            idmsDataUtf8 = null;
            for (AppleAccountVaultCodec.TokenEntry entry : serviceTokens.values()) {
                entry.destroy();
            }
            serviceTokens.clear();
            for (ContinuationHeader cont : continuationHeaders.values()) {
                cont.wipeValue();
            }
            continuationHeaders.clear();
        }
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
                uuidHash = computeUpperSha256HexUtf8(copiedUuid);
                ok = true;
            } finally {
                if (!ok) {
                    if (copiedWatch != null) {
                        copiedWatch.destroy();
                    }
                    wipe(copiedUuid);
                    wipe(uuidHash);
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

    long serverClockOffsetMs() {
        synchronized (stateLock) {
            return serverClockOffsetMs;
        }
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
        byte[] neg1CookieBytes = null;
        String neg1CookieString = null;
        byte[] channelBindingSc = null;
        byte[] salt = null;
        byte[] serverB = null;
        byte[] m1 = null;
        byte[] serverM2 = null;
        byte[] serverNp = null;
        byte[] spdCiphertext = null;
        byte[] spdPlaintext = null;

        try (AppleGsaSrpClient.SrpExchange srp = AppleGsaSrpClient.SrpExchange.start(random)) {
            // --- Neg1: o = "init" ---
            String selectedProtocol;
            int iterations;
            boolean useSaslPrep;
            byte[] a2k = srp.publicKeyA2k();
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
                try (AppleGsaHttpClient.HttpResponse neg1Resp = postGsaPlist(gsUri, headers, reqDict)) {
                    checkNotClosed();
                    if (neg1Resp.statusCode() == 503 && neg1Resp.bodyLength() == 0) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "GSA server requested backoff");
                    }
                    Object parsedNeg1 = parsePlistBody(neg1Resp);
                    try {
                        Map<?, ?> respMap = requireResponseDict(parsedNeg1);
                        RetryDirective statusRetry = inspectStatusAndMaybeRetry(
                                respMap, neg1Resp.statusCode(), false, snap);
                        if (statusRetry != null) {
                            return statusRetry;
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
                        selectedProtocol = spStr;

                        Object rawSalt = respMap.get("s");
                        if (!(rawSalt instanceof byte[] sBytes) || sBytes.length == 0
                                || sBytes.length > AppleGsaSrpClient.MAX_SALT_BYTES) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Invalid SRP salt in GSA Neg1");
                        }
                        salt = sBytes.clone();

                        Integer parsedIter = extractExactInt(respMap.get("i"));
                        if (parsedIter == null
                                || parsedIter.intValue() < 1
                                || parsedIter.intValue() > AppleGsaSrpClient.MAX_PBKDF2_ITERATIONS) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Invalid SRP iteration count in GSA Neg1");
                        }
                        iterations = parsedIter.intValue();

                        Object rawB = respMap.get("B");
                        if (!(rawB instanceof byte[] bBytes) || bBytes.length < 32
                                || bBytes.length > AppleGsaSrpClient.PAD_LEN) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Invalid SRP server public key B in GSA Neg1");
                        }
                        serverB = bBytes.clone();

                        useSaslPrep = respMap.get("p") != null;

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
                    } finally {
                        BoundedXmlPlistParser.wipeDecodedGraph(parsedNeg1);
                    }
                }
            } finally {
                wipe(a2k);
            }

            // Compute M1 from Neg1 challenge.
            try {
                m1 = srp.processChallenge(
                        appleId, password, selectedProtocol, salt, iterations, useSaslPrep, serverB);
            } catch (GeneralSecurityException | IllegalArgumentException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "GSA SRP challenge computation failed",
                        cryptoFailure);
            }

            // --- Neg2: o = "complete" ---
            checkNotClosed();
            try (AnisettePair anisette = fetchAnisettePair(snap)) {
                Map<String, Object> cpd = buildCpd(snap, anisette);
                LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
                reqDict.put("o", "complete");
                reqDict.put("u", appleIdString);
                reqDict.put("M1", m1.clone());
                reqDict.put("cpd", cpd);
                if (neg1CookieString != null) {
                    reqDict.put("c", neg1CookieString);
                } else if (neg1CookieBytes != null) {
                    reqDict.put("c", neg1CookieBytes.clone());
                }
                if (!disregardChannelBindings) {
                    reqDict.put("sc", channelBindingSc.clone());
                }
                Map<String, List<String>> headers = buildAuthKitHeaders(snap, anisette, false);
                try (AppleGsaHttpClient.HttpResponse neg2Resp = postGsaPlist(gsUri, headers, reqDict)) {
                    checkNotClosed();
                    if (!disregardChannelBindings) {
                        byte[] neg2Cert = neg2Resp.peerLeafCertSha256();
                        try {
                            if (neg2Cert != null && !MessageDigest.isEqual(channelBindingSc, neg2Cert)) {
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, neg2Resp.statusCode(),
                                        "TLS leaf certificate changed between Neg1 and Neg2");
                            }
                        } finally {
                            wipe(neg2Cert);
                        }
                    }
                    if (neg2Resp.statusCode() == 503 && neg2Resp.bodyLength() == 0) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "GSA server requested backoff");
                    }

                    Object parsedNeg2 = parsePlistBody(neg2Resp);
                    try {
                        Map<?, ?> respMap = requireResponseDict(parsedNeg2);
                        // Check error/retry Status BEFORE requiring M2/np/spd.
                        RetryDirective statusRetry = inspectStatusAndMaybeRetry(
                                respMap, neg2Resp.statusCode(), true, snap);
                        if (statusRetry != null) {
                            return statusRetry;
                        }
                        Map<?, ?> statusMap = respMap.get("Status") instanceof Map<?, ?> sm ? sm : null;
                        Map<?, ?> statusSource = statusMap != null ? statusMap : respMap;
                        Integer hsc = extractExactInt(statusSource.get("hsc"));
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

                        // Verify M2 and np BEFORE decrypting spd; srp destroys keys immediately on error.
                        try {
                            spdPlaintext = srp.verifyServerAndDecryptSpd(
                                    serverM2,
                                    serverNp,
                                    spdCiphertext,
                                    OFFERED_PROTOCOLS,
                                    disregardChannelBindings,
                                    selectedProtocol,
                                    disregardChannelBindings ? null : channelBindingSc);
                        } catch (GeneralSecurityException | IllegalArgumentException cryptoFailure) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR,
                                    "GSA server cryptographic verification failed",
                                    cryptoFailure);
                        }

                        // Parse & validate ALL spd fields and Neg2 headers into an isolated wipeable
                        // staging bundle BEFORE touching session state (atomic commit / zero partial leak).
                        try (HarvestedData harvested = new HarvestedData()) {
                            extractVerifiedSpdInto(spdPlaintext, harvested);
                            replaceBytesField(harvested.appleIdUtf8, encodeCharsUtf8(appleId),
                                    v -> harvested.appleIdUtf8 = v);
                            harvestResponseHeadersInto(neg2Resp, harvested);

                            if (harvested.altDsidUtf8 == null || harvested.altDsidUtf8.length == 0
                                    || harvested.gsIdmsTokenUtf8 == null
                                    || harvested.gsIdmsTokenUtf8.length == 0) {
                                throw new AuthException(
                                        AuthErrorCode.PROTOCOL_ERROR, null, null, effectiveHsc,
                                        "Verified GSA spd missing mandatory adsid or GsIdmsToken");
                            }

                            String nextSecondaryBagKey = null;
                            State targetState;
                            if (effectiveHsc == 409) {
                                String au = null;
                                if (statusSource.get("au") instanceof String auText
                                        && !auText.isEmpty() && auText.length() <= 64
                                        && !BridgeCodecSupport.hasControlChar(auText)) {
                                    au = auText;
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
                        BoundedXmlPlistParser.wipeDecodedGraph(parsedNeg2);
                    }
                }
            }
        } finally {
            wipe(neg1CookieBytes);
            wipe(channelBindingSc);
            wipe(salt);
            wipe(serverB);
            wipe(m1);
            wipe(serverM2);
            wipe(serverNp);
            wipe(spdCiphertext);
            wipe(spdPlaintext);
        }
    }

    // -------------------------------------------------------------------------
    // Step 2: HSA2 Second-Factor Flows (Trusted Device & SMS)
    // -------------------------------------------------------------------------

    List<TrustedPhoneNumber> triggerTrustedDeviceChallenge() throws IOException {
        URI target;
        RequestSnapshot snap;
        synchronized (stateLock) {
            requireStateLocked(State.AWAITING_SECOND_FACTOR);
            requireNotInFlightLocked();
            target = resolveSecondaryAuthUriLocked();
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        try (RequestSnapshot s = snap;
             AnisettePair anisette = fetchAnisettePair(s)) {
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("Accept", List.of("application/json"));
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "GET", target, AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, null, null, MAX_JSON_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 HarvestedData contHarvested = new HarvestedData();
                 HarvestedData fullHarvested = new HarvestedData()) {
                harvestContinuationHeadersOnlyInto(resp, contHarvested);
                int status = resp.statusCode();
                byte[] body = resp.body();
                try {
                    if (status == 503) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "HSA2 server requested backoff");
                    }
                    List<TrustedPhoneNumber> phones;
                    if (body.length == 0) {
                        if (status < 200 || status >= 300) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.SERVER_ERROR, null, null, status,
                                    "Trusted-device challenge failed with HTTP " + status);
                        }
                        phones = List.of();
                    } else {
                        Object decoded;
                        try {
                            decoded = AppleGsaHttpClient.decodeJsonBounded(body, MAX_JSON_BYTES, 1024);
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
                            checkJsonServiceErrors(map, status);
                        } catch (AuthException serviceErr) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw serviceErr;
                        }
                        if (status < 200 || status >= 300) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.SERVER_ERROR, null, null, status,
                                    "Trusted-device challenge failed with HTTP " + status);
                        }
                        phones = parseTrustedPhoneNumbers(map);
                    }
                    harvestResponseHeadersInto(resp, fullHarvested);
                    synchronized (stateLock) {
                        requireNotClosedLocked();
                        commitHarvestedLocked(fullHarvested);
                    }
                    return phones;
                } finally {
                    wipe(body);
                }
            }
        } finally {
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    AuthOutcome.Authenticated submitTrustedDeviceCode(char[] code) throws IOException {
        validateSixDigitCode(code);
        URI validateUri;
        RequestSnapshot snap;
        synchronized (stateLock) {
            requireStateLocked(State.AWAITING_SECOND_FACTOR);
            requireNotInFlightLocked();
            validateUri = urlBag != null
                    ? urlBag.validateCodeUrl()
                    : AppleGsaHttpClient.DEFAULT_VALIDATE_CODE_URI;
            if (!AppleGsaHttpClient.isAllowedAppleHttpsUri(validateUri)) {
                throw new AuthException(AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Blocked validateCode URL");
            }
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        try (RequestSnapshot s = snap;
             AnisettePair anisette = fetchAnisettePair(s)) {
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("security-code", List.of(new String(code)));

            String method;
            String contentType;
            byte[] bodyBytes = null;
            if (s.idmsDataUtf8 != null && s.idmsDataUtf8.length > 0) {
                method = "POST";
                contentType = "text/x-xml-plist";
                LinkedHashMap<String, Object> root = new LinkedHashMap<>();
                root.put("Header", new LinkedHashMap<String, Object>());
                LinkedHashMap<String, Object> reqDict = new LinkedHashMap<>();
                reqDict.put("idmsdata", decodeStrictHeaderAscii(s.idmsDataUtf8, "X-Apple-I-IdMS-Data"));
                root.put("Request", reqDict);
                bodyBytes = BoundedXmlPlistParser.encodeXmlPlist(
                        root, MAX_PLIST_BYTES, MAX_PLIST_DEPTH, MAX_PLIST_NODES);
            } else {
                method = "GET";
                contentType = null;
                headers.put("Accept", List.of("*/*"));
            }

            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    method, validateUri, AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, contentType, bodyBytes, MAX_PLIST_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 HarvestedData contHarvested = new HarvestedData();
                 HarvestedData fullHarvested = new HarvestedData()) {
                int status = resp.statusCode();
                harvestContinuationHeadersOnlyInto(resp, contHarvested);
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
                            inspectNonRetryStatus(respMap, status);
                        } catch (AuthException statusErr) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw statusErr;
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
                harvestResponseHeadersInto(resp, fullHarvested);
                synchronized (stateLock) {
                    requireNotClosedLocked();
                    commitHarvestedLocked(fullHarvested);
                    updatedAtEpochMs = wallClockMs.getAsLong();
                    state = State.AUTHENTICATED;
                    return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                }
            } finally {
                wipe(bodyBytes);
            }
        } finally {
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    void requestSmsCode(int phoneNumberId) throws IOException {
        if (phoneNumberId < 0) {
            throw new IllegalArgumentException("Invalid phoneNumberId");
        }
        RequestSnapshot snap;
        synchronized (stateLock) {
            requireStateLocked(State.AWAITING_SECOND_FACTOR);
            requireNotInFlightLocked();
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        String json = "{\"phoneNumber\":{\"id\":" + phoneNumberId + "},\"mode\":\"sms\"}";
        byte[] bodyBytes = json.getBytes(StandardCharsets.UTF_8);
        try (RequestSnapshot s = snap;
             AnisettePair anisette = fetchAnisettePair(s)) {
            Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
            headers.put("Accept", List.of("application/json"));
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "PUT", AppleGsaHttpClient.DEFAULT_SMS_REQUEST_URI,
                    AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, "application/json", bodyBytes, MAX_JSON_BYTES);
                 AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                 HarvestedData contHarvested = new HarvestedData();
                 HarvestedData fullHarvested = new HarvestedData()) {
                harvestContinuationHeadersOnlyInto(resp, contHarvested);
                int status = resp.statusCode();
                byte[] respBody = resp.body();
                try {
                    if (status == 503) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "SMS challenge server requested backoff");
                    }
                    if (respBody.length > 0) {
                        Object decoded;
                        try {
                            decoded = AppleGsaHttpClient.decodeJsonBounded(respBody, MAX_JSON_BYTES, 1024);
                        } catch (IOException parseFailure) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw parseFailure;
                        }
                        if (decoded instanceof Map<?, ?> map) {
                            try {
                                checkJsonServiceErrors(map, status);
                            } catch (AuthException serviceErr) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw serviceErr;
                            }
                        }
                    }
                    if (status < 200 || status >= 300) {
                        commitContinuationAndCheckClosed(contHarvested);
                        throw new AuthException(
                                AuthErrorCode.SERVER_ERROR, null, null, status,
                                "SMS code request failed with HTTP " + status);
                    }
                    harvestResponseHeadersInto(resp, fullHarvested);
                    synchronized (stateLock) {
                        requireNotClosedLocked();
                        commitHarvestedLocked(fullHarvested);
                    }
                } finally {
                    wipe(respBody);
                }
            }
        } finally {
            wipe(bodyBytes);
            synchronized (stateLock) {
                operationInFlight = false;
            }
        }
    }

    AuthOutcome.Authenticated submitSmsCode(int phoneNumberId, char[] code) throws IOException {
        if (phoneNumberId < 0) {
            throw new IllegalArgumentException("Invalid phoneNumberId");
        }
        validateSixDigitCode(code);

        RequestSnapshot snap;
        synchronized (stateLock) {
            requireStateLocked(State.AWAITING_SECOND_FACTOR);
            requireNotInFlightLocked();
            operationInFlight = true;
            try {
                snap = captureSnapshotLocked();
            } catch (Throwable failure) {
                operationInFlight = false;
                throw failure;
            }
        }

        byte[] bodyBytes = null;
        try (RequestSnapshot s = snap) {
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

            try (AnisettePair anisette = fetchAnisettePair(s)) {
                Map<String, List<String>> headers = buildAuthKitHeaders(s, anisette, true);
                headers.put("Accept", List.of("application/json"));
                try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                        "POST", AppleGsaHttpClient.DEFAULT_SMS_SUBMIT_URI,
                        AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                        headers, "application/json", bodyBytes, MAX_JSON_BYTES);
                     AppleGsaHttpClient.HttpResponse resp = transport.execute(req);
                     HarvestedData contHarvested = new HarvestedData();
                     HarvestedData fullHarvested = new HarvestedData()) {
                    int status = resp.statusCode();
                    harvestContinuationHeadersOnlyInto(resp, contHarvested);
                    byte[] respBody = resp.body();
                    try {
                        if (status == 503) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                    "SMS verification server requested backoff");
                        }
                        if (respBody.length > 0) {
                            Object decoded;
                            try {
                                decoded = AppleGsaHttpClient.decodeJsonBounded(respBody, MAX_JSON_BYTES, 1024);
                            } catch (IOException parseFailure) {
                                commitContinuationAndCheckClosed(contHarvested);
                                throw parseFailure;
                            }
                            if (decoded instanceof Map<?, ?> map) {
                                try {
                                    checkJsonServiceErrors(map, status);
                                } catch (AuthException serviceErr) {
                                    commitContinuationAndCheckClosed(contHarvested);
                                    throw serviceErr;
                                }
                            }
                        }
                        if (status < 200 || status >= 300) {
                            commitContinuationAndCheckClosed(contHarvested);
                            throw new AuthException(
                                    AuthErrorCode.SERVER_ERROR, null, null, status,
                                    "SMS code verification failed with HTTP " + status);
                        }
                    } finally {
                        wipe(respBody);
                    }

                    // Direct post-2FA HTTP response header harvesting (NO SRP complete re-run).
                    harvestResponseHeadersInto(resp, fullHarvested);
                    synchronized (stateLock) {
                        requireNotClosedLocked();
                        commitHarvestedLocked(fullHarvested);
                        updatedAtEpochMs = wallClockMs.getAsLong();
                        state = State.AUTHENTICATED;
                        return new AuthOutcome.Authenticated(sanitizedStatusLocked());
                    }
                }
            }
        } finally {
            wipe(bodyBytes);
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
        byte[] etBytes = null;
        byte[] etPlain = null;
        Object parsedEt = null;
        try (RequestSnapshot s = snap;
             HarvestedData harvested = new HarvestedData()) {
            if (s.urlBag == null) {
                s.urlBag = AppleGsaHttpClient.fetchUrlBag(
                        transport, s.altDsidUtf8, null,
                        companionClientInfo, s.localDeviceUuidUtf8, locale, timeZone);
                s.urlBagUpdated = true;
                checkNotClosed();
            }
            URI gsUri = s.urlBag.gsServiceUrl();

            try {
                checksum = AppleGsaSrpClient.computeAppTokensChecksum(
                        s.sessionKeySk, s.altDsidUtf8, validatedAppIds);
            } catch (GeneralSecurityException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "Failed to compute apptokens checksum",
                        cryptoFailure);
            }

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
                try (AppleGsaHttpClient.HttpResponse resp = postGsaPlist(gsUri, headers, reqDict)) {
                    checkNotClosed();
                    if (resp.statusCode() == 503 && resp.bodyLength() == 0) {
                        throw new AuthException(
                                AuthErrorCode.SERVER_BACKOFF, null, null, 503,
                                "GSA apptokens server requested backoff");
                    }
                    Object parsedResp = parsePlistBody(resp);
                    try {
                        Map<?, ?> respMap = requireResponseDict(parsedResp);
                        inspectNonRetryStatus(respMap, resp.statusCode());
                        Object rawEt = respMap.get("et");
                        if (!(rawEt instanceof byte[] etRaw) || etRaw.length < AppleGsaSrpClient.MIN_ET_BYTES) {
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, resp.statusCode(),
                                    "Missing or invalid et payload in apptokens response");
                        }
                        etBytes = etRaw.clone();
                    } finally {
                        BoundedXmlPlistParser.wipeDecodedGraph(parsedResp);
                    }
                }
            }

            try {
                etPlain = AppleGsaSrpClient.decryptAppTokensEt(s.sessionKeySk, etBytes);
            } catch (GeneralSecurityException cryptoFailure) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR,
                        "Failed to decrypt apptokens et payload",
                        cryptoFailure);
            }

            parsedEt = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    etPlain, AppleGsaSrpClient.MAX_ET_BYTES, MAX_PLIST_DEPTH, 2048);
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
            mergePlistTokenMapInto(tokensMap, harvested);

            synchronized (stateLock) {
                requireNotClosedLocked();
                if (s.urlBagUpdated) {
                    this.urlBag = s.urlBag;
                }
                commitHarvestedLocked(harvested);
                updatedAtEpochMs = wallClockMs.getAsLong();
                return sanitizedStatusLocked();
            }
        } finally {
            wipe(checksum);
            wipe(etBytes);
            wipe(etPlain);
            BoundedXmlPlistParser.wipeDecodedGraph(parsedEt);
            synchronized (stateLock) {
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
                (idmsDataUtf8 != null && idmsDataUtf8.length > 0)
                        || serviceTokens.containsKey(AppleAccountVaultCodec.TOKEN_IDMSDATA),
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
                        serviceTokens);
            } finally {
                wipe(companionUrlBytes);
            }
        }
    }

    void destroy() {
        synchronized (stateLock) {
            state = State.CLOSED;
            urlBag = null;
            serverClockOffsetMs = 0L;
            clearSessionTokensOnlyLocked();
            wipe(localDeviceUuidUtf8);
            wipe(localUserUuidHashUpperHexUtf8);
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
    // Internal Snapshot, Commit, Anisette, Header, and CPD Construction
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
        LinkedHashMap<String, ContinuationHeader> cCont = new LinkedHashMap<>();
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
            for (Map.Entry<String, ContinuationHeader> entry : continuationHeaders.entrySet()) {
                cCont.put(entry.getKey(), entry.getValue().copy());
            }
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
                    urlBag,
                    serverClockOffsetMs);
            ok = true;
            return snap;
        } finally {
            if (!ok) {
                wipe(cLocalUuid);
                wipe(cLocalLu);
                if (cWatch != null) {
                    cWatch.destroy();
                }
                wipe(cAltDsid);
                wipe(cGsIdms);
                wipe(cSk);
                wipe(cCookie);
                wipe(cIdmsData);
                for (ContinuationHeader cont : cCont.values()) {
                    cont.wipeValue();
                }
                cCont.clear();
            }
        }
    }

    private void commitContinuationAndCheckClosed(HarvestedData contHarvested) {
        synchronized (stateLock) {
            requireNotClosedLocked();
            commitContinuationOnlyLocked(contHarvested);
        }
    }

    private void commitContinuationOnlyLocked(HarvestedData harvested) {
        if (!harvested.continuationHeaders.isEmpty()) {
            for (Map.Entry<String, ContinuationHeader> entry : harvested.continuationHeaders.entrySet()) {
                String lowerKey = entry.getKey();
                ContinuationHeader incoming = entry.getValue();
                if (!continuationHeaders.containsKey(lowerKey)
                        && continuationHeaders.size() >= MAX_CONTINUATION_HEADERS) {
                    incoming.wipeValue();
                    continue;
                }
                ContinuationHeader old = continuationHeaders.put(lowerKey, incoming);
                if (old != null) {
                    old.wipeValue();
                }
            }
            harvested.continuationHeaders.clear();
        }
        if (harvested.idmsDataUtf8 != null) {
            byte[] owned = harvested.idmsDataUtf8;
            harvested.idmsDataUtf8 = null;
            replaceBytesField(idmsDataUtf8, owned, v -> idmsDataUtf8 = v);
        }
    }

    private void commitHarvestedLocked(HarvestedData harvested) throws AuthException {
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

        if (harvested.appleIdUtf8 != null) {
            byte[] owned = harvested.appleIdUtf8;
            harvested.appleIdUtf8 = null;
            replaceBytesField(appleIdUtf8, owned, v -> appleIdUtf8 = v);
        }
        if (harvested.altDsidUtf8 != null) {
            byte[] owned = harvested.altDsidUtf8;
            harvested.altDsidUtf8 = null;
            replaceBytesField(altDsidUtf8, owned, v -> altDsidUtf8 = v);
        }
        if (harvested.dsidUtf8 != null) {
            byte[] owned = harvested.dsidUtf8;
            harvested.dsidUtf8 = null;
            replaceBytesField(dsidUtf8, owned, v -> dsidUtf8 = v);
        }
        if (harvested.gsIdmsTokenUtf8 != null) {
            byte[] owned = harvested.gsIdmsTokenUtf8;
            harvested.gsIdmsTokenUtf8 = null;
            replaceBytesField(gsIdmsTokenUtf8, owned, v -> gsIdmsTokenUtf8 = v);
        }
        if (harvested.sessionKeySk != null) {
            byte[] owned = harvested.sessionKeySk;
            harvested.sessionKeySk = null;
            replaceBytesField(sessionKeySk, owned, v -> sessionKeySk = v);
        }
        if (harvested.encryptedSessionKey != null) {
            byte[] owned = harvested.encryptedSessionKey;
            harvested.encryptedSessionKey = null;
            replaceBytesField(encryptedSessionKey, owned, v -> encryptedSessionKey = v);
        }
        if (harvested.sessionCookieC != null) {
            byte[] owned = harvested.sessionCookieC;
            harvested.sessionCookieC = null;
            replaceBytesField(sessionCookieC, owned, v -> sessionCookieC = v);
        }
        if (harvested.sessionCookieIsString != null) {
            sessionCookieIsString = harvested.sessionCookieIsString.booleanValue();
        }
        if (harvested.petTokenUtf8 != null) {
            byte[] owned = harvested.petTokenUtf8;
            harvested.petTokenUtf8 = null;
            replaceBytesField(petTokenUtf8, owned, v -> petTokenUtf8 = v);
        }
        if (harvested.hbTokenUtf8 != null) {
            byte[] owned = harvested.hbTokenUtf8;
            harvested.hbTokenUtf8 = null;
            replaceBytesField(hbTokenUtf8, owned, v -> hbTokenUtf8 = v);
        }
        if (harvested.shortLivedTokenUtf8 != null) {
            byte[] owned = harvested.shortLivedTokenUtf8;
            harvested.shortLivedTokenUtf8 = null;
            replaceBytesField(shortLivedTokenUtf8, owned, v -> shortLivedTokenUtf8 = v);
        }
        if (harvested.continuationKeyUtf8 != null) {
            byte[] owned = harvested.continuationKeyUtf8;
            harvested.continuationKeyUtf8 = null;
            replaceBytesField(continuationKeyUtf8, owned, v -> continuationKeyUtf8 = v);
        }
        if (harvested.passwordResetKeyUtf8 != null) {
            byte[] owned = harvested.passwordResetKeyUtf8;
            harvested.passwordResetKeyUtf8 = null;
            replaceBytesField(passwordResetKeyUtf8, owned, v -> passwordResetKeyUtf8 = v);
        }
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
        if (anisetteMode == AnisetteMode.WATCH_DIRECT) {
            WatchAnisetteCodec.AnisetteData watchData = watchAnisetteSource.fetchFresh();
            if (watchData == null || watchData.isDestroyed()) {
                throw new IOException("Watch Anisette source returned empty data");
            }
            try {
                validateAnisetteHeaderBytes(watchData);
            } catch (IOException | RuntimeException invalid) {
                watchData.destroy();
                throw invalid;
            }
            AnisettePair pair = new AnisettePair(watchData, snap.watchDevice != null ? watchData : null, true);
            try {
                checkNotClosed();
                return pair;
            } catch (RuntimeException closed) {
                pair.close();
                throw closed;
            }
        }
        WatchAnisetteCodec.AnisetteData companionData = companionAnisetteSource.fetchFresh();
        if (companionData == null || companionData.isDestroyed()) {
            throw new IOException("Companion Anisette source returned empty data");
        }
        try {
            validateAnisetteHeaderBytes(companionData);
        } catch (IOException | RuntimeException invalid) {
            companionData.destroy();
            throw invalid;
        }
        WatchAnisetteCodec.AnisetteData watchData = null;
        if (snap.watchDevice != null && watchAnisetteSource != null) {
            try {
                watchData = watchAnisetteSource.fetchFresh();
                if (watchData != null) {
                    if (watchData.isDestroyed()) {
                        throw new IOException("Watch Anisette source returned destroyed data");
                    }
                    validateAnisetteHeaderBytes(watchData);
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

    private static void validateAnisetteHeaderBytes(WatchAnisetteCodec.AnisetteData data)
            throws AuthException {
        byte[] otp = data.oneTimePasswordUtf8();
        byte[] mid = data.machineIdUtf8();
        try {
            if (otp == null || otp.length == 0 || !isPrintableAsciiHeaderBytes(otp)) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Anisette oneTimePassword contains invalid HTTP header bytes");
            }
            if (mid == null || mid.length == 0 || !isPrintableAsciiHeaderBytes(mid)) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Anisette machineId contains invalid HTTP header bytes");
            }
        } finally {
            wipe(otp);
            wipe(mid);
        }
    }

    private Map<String, List<String>> buildAuthKitHeaders(
            RequestSnapshot snap,
            AnisettePair anisette,
            boolean includeIdentityAndContinuation) throws AuthException {
        LinkedHashMap<String, List<String>> headers = new LinkedHashMap<>();
        String clientTime = formatClientTime(snap.serverClockOffsetMs);

        byte[] primaryOtp = anisette.primary.oneTimePasswordUtf8();
        byte[] primaryMid = anisette.primary.machineIdUtf8();
        try {
            headers.put("X-Apple-I-MD", List.of(decodeStrictHeaderAscii(primaryOtp, "X-Apple-I-MD")));
            headers.put("X-Apple-I-MD-M", List.of(decodeStrictHeaderAscii(primaryMid, "X-Apple-I-MD-M")));
        } finally {
            wipe(primaryOtp);
            wipe(primaryMid);
        }
        headers.put("X-Apple-I-MD-RINFO", List.of(anisette.primary.routingInfoUnsignedString()));
        headers.put("X-Apple-I-MD-LU",
                List.of(decodeStrictHeaderAscii(snap.localUserUuidHashUpperHexUtf8, "X-Apple-I-MD-LU")));
        headers.put("X-MMe-Client-Info", List.of(companionClientInfo));
        headers.put("X-Mme-Device-Id",
                List.of(decodeStrictHeaderAscii(snap.localDeviceUuidUtf8, "X-Mme-Device-Id")));
        headers.put("X-Apple-I-Client-Time", List.of(clientTime));
        headers.put("X-Apple-I-TimeZone", List.of(timeZone));
        headers.put("X-Apple-I-Locale", List.of(locale));

        if (snap.watchDevice != null && anisette.proxiedWatch != null) {
            byte[] pOtp = anisette.proxiedWatch.oneTimePasswordUtf8();
            byte[] pMid = anisette.proxiedWatch.machineIdUtf8();
            byte[] pClientInfo = snap.watchDevice.serverFriendlyDescriptionUtf8();
            byte[] pDeviceId = snap.watchDevice.uniqueDeviceIdentifierUtf8();
            try {
                headers.put("X-Apple-I-Proxied-MD",
                        List.of(decodeStrictHeaderAscii(pOtp, "X-Apple-I-Proxied-MD")));
                headers.put("X-Apple-I-Proxied-MD-M",
                        List.of(decodeStrictHeaderAscii(pMid, "X-Apple-I-Proxied-MD-M")));
                headers.put("X-Apple-I-Proxied-MD-RINFO",
                        List.of(anisette.proxiedWatch.routingInfoUnsignedString()));
                if (pClientInfo != null && pClientInfo.length > 0) {
                    headers.put("X-MMe-Proxied-Client-Info",
                            List.of(decodeStrictHeaderAscii(pClientInfo, "X-MMe-Proxied-Client-Info")));
                }
                if (pDeviceId != null && pDeviceId.length > 0) {
                    headers.put("X-Mme-Proxied-Device-Id",
                            List.of(decodeStrictHeaderAscii(pDeviceId, "X-Mme-Proxied-Device-Id")));
                }
                headers.put("X-Apple-I-Proxied-ICSCREC", List.of("true"));
                headers.put("X-Apple-I-Proxied-PRK-Gen", List.of("true"));
            } finally {
                wipe(pOtp);
                wipe(pMid);
                wipe(pClientInfo);
                wipe(pDeviceId);
            }
        }

        if (includeIdentityAndContinuation) {
            headers.put("X-Apple-Identity-Token",
                    List.of(buildIdentityTokenHeaderValue(snap.altDsidUtf8, snap.gsIdmsTokenUtf8)));
            for (ContinuationHeader cont : snap.continuationHeaders.values()) {
                if (!isValidHttpHeaderName(cont.originalName())) {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Invalid continuation HTTP header name");
                }
                headers.put(cont.originalName(),
                        List.of(decodeStrictHeaderAscii(cont.valueUtf8(), "X-Apple-I-Cont")));
            }
            if (snap.idmsDataUtf8 != null && snap.idmsDataUtf8.length > 0) {
                headers.put("X-Apple-I-IdMS-Data",
                        List.of(decodeStrictHeaderAscii(snap.idmsDataUtf8, "X-Apple-I-IdMS-Data")));
            }
        }
        return headers;
    }

    private Map<String, Object> buildCpd(RequestSnapshot snap, AnisettePair anisette)
            throws AuthException {
        LinkedHashMap<String, Object> cpd = new LinkedHashMap<>();
        cpd.put("bootstrap", Boolean.TRUE);
        cpd.put("icscrec", Boolean.TRUE);
        cpd.put("pbe", Boolean.FALSE);
        cpd.put("prkgen", Boolean.TRUE);

        byte[] primaryOtp = anisette.primary.oneTimePasswordUtf8();
        byte[] primaryMid = anisette.primary.machineIdUtf8();
        try {
            cpd.put("X-Apple-I-MD", decodeStrictHeaderAscii(primaryOtp, "X-Apple-I-MD"));
            cpd.put("X-Apple-I-MD-M", decodeStrictHeaderAscii(primaryMid, "X-Apple-I-MD-M"));
        } finally {
            wipe(primaryOtp);
            wipe(primaryMid);
        }
        cpd.put("X-Apple-I-MD-RINFO", anisette.primary.routingInfoUnsignedString());
        cpd.put("X-Apple-I-MD-LU",
                decodeStrictHeaderAscii(snap.localUserUuidHashUpperHexUtf8, "X-Apple-I-MD-LU"));
        cpd.put("X-Mme-Device-Id",
                decodeStrictHeaderAscii(snap.localDeviceUuidUtf8, "X-Mme-Device-Id"));
        cpd.put("X-MMe-Client-Info", companionClientInfo);
        cpd.put("X-Apple-I-Client-Time", formatClientTime(snap.serverClockOffsetMs));
        cpd.put("X-Apple-I-TimeZone", timeZone);
        cpd.put("X-Apple-I-Locale", locale);

        if (snap.watchDevice != null && anisette.proxiedWatch != null) {
            byte[] pOtp = anisette.proxiedWatch.oneTimePasswordUtf8();
            byte[] pMid = anisette.proxiedWatch.machineIdUtf8();
            byte[] pClientInfo = snap.watchDevice.serverFriendlyDescriptionUtf8();
            byte[] pDeviceId = snap.watchDevice.uniqueDeviceIdentifierUtf8();
            try {
                cpd.put("X-Apple-I-Proxied-MD", decodeStrictHeaderAscii(pOtp, "X-Apple-I-Proxied-MD"));
                cpd.put("X-Apple-I-Proxied-MD-M", decodeStrictHeaderAscii(pMid, "X-Apple-I-Proxied-MD-M"));
                cpd.put("X-Apple-I-Proxied-MD-RINFO", anisette.proxiedWatch.routingInfoUnsignedString());
                if (pClientInfo != null && pClientInfo.length > 0) {
                    cpd.put("X-MMe-Proxied-Client-Info",
                            decodeStrictHeaderAscii(pClientInfo, "X-MMe-Proxied-Client-Info"));
                }
                if (pDeviceId != null && pDeviceId.length > 0) {
                    cpd.put("X-Mme-Proxied-Device-Id",
                            decodeStrictHeaderAscii(pDeviceId, "X-Mme-Proxied-Device-Id"));
                }
                cpd.put("X-Apple-I-Proxied-ICSCREC", Boolean.TRUE);
                cpd.put("X-Apple-I-Proxied-PRK-Gen", Boolean.TRUE);
            } finally {
                wipe(pOtp);
                wipe(pMid);
                wipe(pClientInfo);
                wipe(pDeviceId);
            }
        }
        return cpd;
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
                    envelope, MAX_PLIST_BYTES, MAX_PLIST_DEPTH, MAX_PLIST_NODES);
            headers.put("Accept", List.of("*/*"));
            try (AppleGsaHttpClient.HttpRequest req = new AppleGsaHttpClient.HttpRequest(
                    "POST", uri, AppleGsaHttpClient.EndpointPolicy.APPLE_GSA,
                    headers, "text/x-xml-plist", bodyBytes, MAX_PLIST_BYTES)) {
                return transport.execute(req);
            }
        } finally {
            wipe(bodyBytes);
            BoundedXmlPlistParser.wipeDecodedGraph(requestDict);
        }
    }

    private static String buildIdentityTokenHeaderValue(byte[] altDsid, byte[] gsIdmsToken)
            throws AuthException {
        if (altDsid == null || altDsid.length == 0
                || gsIdmsToken == null || gsIdmsToken.length == 0) {
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Missing GSA identity token prerequisites");
        }
        byte[] combined = new byte[altDsid.length + 1 + gsIdmsToken.length];
        byte[] encoded = null;
        try {
            System.arraycopy(altDsid, 0, combined, 0, altDsid.length);
            combined[altDsid.length] = ':';
            System.arraycopy(gsIdmsToken, 0, combined, altDsid.length + 1, gsIdmsToken.length);
            encoded = Base64.getEncoder().encode(combined);
            return new String(encoded, StandardCharsets.US_ASCII);
        } finally {
            wipe(combined);
            wipe(encoded);
        }
    }

    private String formatClientTime(long clockOffsetMs) {
        long adjustedMs = wallClockMs.getAsLong() + clockOffsetMs;
        return APPLE_CLIENT_TIME_FORMAT.format(Instant.ofEpochMilli(adjustedMs));
    }

    // -------------------------------------------------------------------------
    // Status Inspection & Error Mapping
    // -------------------------------------------------------------------------

    private RetryDirective inspectStatusAndMaybeRetry(
            Map<?, ?> respMap, int httpStatus, boolean allowHsc409, RequestSnapshot snap)
            throws AuthException {
        Map<?, ?> statusSource = resolveStatusSource(respMap, httpStatus);
        Integer hscObj = extractExactInt(statusSource.get("hsc"));
        Long ecObj = parseFlexibleIntegralLong(statusSource.get("ec"));
        Long secObj = parseFlexibleIntegralLong(statusSource.get("sec"));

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
                applyServerClockAdjustment(statusSource.get("st"), snap);
                return RetryDirective.anisetteOrClock(443);
            }
            if (hsc == 433) {
                throw new AuthException(
                        AuthErrorCode.ANISETTE_REPROVISIONING_REQUIRED, ecObj, secObj, 433,
                        "Anisette reprovisioning required");
            }
            if (hsc == 434) {
                throw new AuthException(
                        AuthErrorCode.ANISETTE_RESYNC_REQUIRED, ecObj, secObj, 434,
                        "Anisette resync required");
            }
            if (hsc == 503) {
                throw new AuthException(
                        AuthErrorCode.SERVER_BACKOFF, ecObj, secObj, 503,
                        "GSA server requested backoff");
            }
        }

        if (ecObj != null && ecObj.longValue() != 0L) {
            throw mapAppleError(ecObj.longValue(), secObj, hscObj != null ? hscObj : httpStatus);
        }

        if (hscObj != null) {
            int hsc = hscObj.intValue();
            boolean allowed = hsc == 0 || hsc == 200 || (allowHsc409 && hsc == 409);
            if (!allowed) {
                throw new AuthException(
                        AuthErrorCode.SERVER_ERROR, ecObj, secObj, hsc,
                        "Unexpected GSA status hsc=" + hsc);
            }
        }

        if (httpStatus < 200 || httpStatus >= 300) {
            throw new AuthException(
                    httpStatus == 503 ? AuthErrorCode.SERVER_BACKOFF : AuthErrorCode.SERVER_ERROR,
                    ecObj, secObj, httpStatus,
                    "GSA request failed with HTTP " + httpStatus);
        }
        return null;
    }

    private void inspectNonRetryStatus(Map<?, ?> respMap, int httpStatus) throws AuthException {
        Map<?, ?> statusSource = resolveStatusSource(respMap, httpStatus);
        Integer hscObj = extractExactInt(statusSource.get("hsc"));
        Long ecObj = parseFlexibleIntegralLong(statusSource.get("ec"));
        Long secObj = parseFlexibleIntegralLong(statusSource.get("sec"));

        if (hscObj != null) {
            int hsc = hscObj.intValue();
            if (hsc == 433) {
                throw new AuthException(
                        AuthErrorCode.ANISETTE_REPROVISIONING_REQUIRED, ecObj, secObj, 433,
                        "Anisette reprovisioning required");
            }
            if (hsc == 434) {
                throw new AuthException(
                        AuthErrorCode.ANISETTE_RESYNC_REQUIRED, ecObj, secObj, 434,
                        "Anisette resync required");
            }
            if (hsc == 503) {
                throw new AuthException(
                        AuthErrorCode.SERVER_BACKOFF, ecObj, secObj, 503,
                        "GSA server requested backoff");
            }
        }
        if (ecObj != null && ecObj.longValue() != 0L) {
            throw mapAppleError(ecObj.longValue(), secObj, hscObj != null ? hscObj : httpStatus);
        }
        if (hscObj != null && hscObj.intValue() != 0 && hscObj.intValue() != 200) {
            throw new AuthException(
                    AuthErrorCode.SERVER_ERROR, ecObj, secObj, hscObj,
                    "Unexpected GSA status hsc=" + hscObj);
        }
        if (httpStatus < 200 || httpStatus >= 300) {
            throw new AuthException(
                    httpStatus == 503 ? AuthErrorCode.SERVER_BACKOFF : AuthErrorCode.SERVER_ERROR,
                    ecObj, secObj, httpStatus,
                    "GSA request failed with HTTP " + httpStatus);
        }
    }

    private static Map<?, ?> resolveStatusSource(Map<?, ?> respMap, int httpStatus)
            throws AuthException {
        Object rawStatus = respMap.get("Status");
        if (rawStatus == null) {
            return respMap;
        }
        if (rawStatus instanceof Map<?, ?> statusMap) {
            return statusMap;
        }
        throw new AuthException(
                AuthErrorCode.PROTOCOL_ERROR, null, null, httpStatus,
                "Unexpected GSA Status field type");
    }

    private void applyServerClockAdjustment(Object rawServerTime, RequestSnapshot snap) {
        if (rawServerTime == null) {
            return;
        }
        Long serverEpochMs = null;
        if (rawServerTime instanceof Number num) {
            double d = num.doubleValue();
            if (Double.isFinite(d) && d > 0.0) {
                long v = (long) d;
                serverEpochMs = v < 10_000_000_000L ? (v * 1000L) : v;
            }
        } else if (rawServerTime instanceof String text) {
            String trimmed = text.trim();
            if (!trimmed.isEmpty()) {
                try {
                    long parsed = Long.parseLong(trimmed);
                    if (parsed > 0L) {
                        serverEpochMs = parsed < 10_000_000_000L ? (parsed * 1000L) : parsed;
                    }
                } catch (NumberFormatException notNumeric) {
                    try {
                        serverEpochMs = Instant.parse(trimmed).toEpochMilli();
                    } catch (DateTimeParseException ignored) {
                        serverEpochMs = null;
                    }
                }
            }
        }
        if (serverEpochMs != null) {
            long offset = serverEpochMs.longValue() - wallClockMs.getAsLong();
            if (offset >= -MAX_CLOCK_OFFSET_MS && offset <= MAX_CLOCK_OFFSET_MS) {
                snap.serverClockOffsetMs = offset;
                snap.clockOffsetUpdated = true;
            }
        }
    }

    private static AuthException mapAppleError(long ec, Long sec, Integer hsc) {
        if (ec == -22406L || ec == -20101L || ec == -22407L) {
            return new AuthException(
                    AuthErrorCode.INVALID_CREDENTIALS, ec, sec, hsc,
                    "Apple ID or password was rejected");
        }
        if (ec == -22411L) {
            return new AuthException(
                    AuthErrorCode.INVALID_MASTER_TOKEN, ec, sec, hsc,
                    "Apple GSA master token is expired or invalid");
        }
        if (ec == -21669L) {
            return new AuthException(
                    AuthErrorCode.INVALID_SECOND_FACTOR_CODE, ec, sec, hsc,
                    "Incorrect verification code");
        }
        return new AuthException(
                AuthErrorCode.SERVER_ERROR, ec, sec, hsc,
                "Apple GSA returned error code " + ec
                        + (sec != null ? (" (sub=" + sec + ")") : ""));
    }

    private void checkJsonServiceErrors(Map<?, ?> jsonMap, int httpStatus) throws AuthException {
        Object rawErrors = jsonMap.get("serviceErrors");
        if (!(rawErrors instanceof List<?> errors) || errors.isEmpty()) {
            return;
        }
        for (int i = 0; i < errors.size(); i++) {
            Object item = errors.get(i);
            if (!(item instanceof Map<?, ?> errMap)) {
                continue;
            }
            Long code = parseFlexibleIntegralLong(errMap.get("code"));
            if (code != null && code.longValue() != 0L) {
                throw mapAppleError(code.longValue(), null, httpStatus);
            }
        }
        if (httpStatus < 200 || httpStatus >= 300) {
            throw new AuthException(
                    AuthErrorCode.SERVER_ERROR, null, null, httpStatus,
                    "Apple HSA2 service error (HTTP " + httpStatus + ")");
        }
    }

    // -------------------------------------------------------------------------
    // SPD Extraction & Post-2FA HTTP Response Header Harvesting (Off-Lock Staging)
    // -------------------------------------------------------------------------

    private void extractVerifiedSpdInto(byte[] spdPlaintext, HarvestedData target) throws IOException {
        Object parsedSpd = BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                spdPlaintext, AppleGsaSrpClient.MAX_SPD_BYTES, MAX_PLIST_DEPTH, 2048);
        try {
            if (!(parsedSpd instanceof Map<?, ?> spd)) {
                throw new AuthException(
                        AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Decrypted GSA spd is not a dictionary");
            }

            byte[] parsedAdsid = extractUtf8OrBytes(spd.get("adsid"));
            if (parsedAdsid != null) {
                replaceBytesField(target.altDsidUtf8, parsedAdsid, v -> target.altDsidUtf8 = v);
            }

            byte[] parsedMasterToken = extractUtf8OrBytes(spd.get("GsIdmsToken"));
            if (parsedMasterToken != null) {
                replaceBytesField(target.gsIdmsTokenUtf8, parsedMasterToken, v -> target.gsIdmsTokenUtf8 = v);
            }

            Object rawSk = spd.get("sk");
            if (rawSk != null) {
                if (!(rawSk instanceof byte[] skBytes) || skBytes.length != AppleGsaSrpClient.SESSION_KEY_LEN) {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Invalid sk length in GSA spd");
                }
                replaceBytesField(target.sessionKeySk, skBytes.clone(), v -> target.sessionKeySk = v);
            }

            Object rawCookie = spd.get("c");
            if (rawCookie != null) {
                if (rawCookie instanceof String cs) {
                    byte[] cBytes = cs.getBytes(StandardCharsets.UTF_8);
                    if (cBytes.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                        wipe(cBytes);
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "GSA spd cookie c exceeds maximum byte size");
                    }
                    replaceBytesField(target.sessionCookieC, cBytes, v -> target.sessionCookieC = v);
                    target.sessionCookieIsString = Boolean.TRUE;
                } else if (rawCookie instanceof byte[] cb) {
                    if (cb.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "GSA spd cookie c exceeds maximum byte size");
                    }
                    replaceBytesField(target.sessionCookieC, cb.clone(), v -> target.sessionCookieC = v);
                    target.sessionCookieIsString = Boolean.FALSE;
                } else {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Unexpected plist type for spd cookie c");
                }
            }

            Object rawDsid = spd.get("dsid");
            if (rawDsid instanceof String ds && !ds.isEmpty()) {
                byte[] dsidBytes = encodeBoundedResponseHeaderUtf8(ds);
                if (dsidBytes != null) {
                    replaceBytesField(target.dsidUtf8, dsidBytes, v -> target.dsidUtf8 = v);
                }
            } else if (rawDsid instanceof Long dl) {
                replaceBytesField(target.dsidUtf8,
                        Long.toString(dl.longValue()).getBytes(StandardCharsets.US_ASCII),
                        v -> target.dsidUtf8 = v);
            }

            Object rawIdmsData = spd.get("idmsdata");
            if (rawIdmsData != null) {
                byte[] parsedIdmsData;
                if (rawIdmsData instanceof String s) {
                    if (s.isEmpty()) {
                        parsedIdmsData = null;
                    } else {
                        parsedIdmsData = s.getBytes(StandardCharsets.UTF_8);
                        if (parsedIdmsData.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                                || !isPrintableAsciiHeaderString(s)
                                || !isPrintableAsciiHeaderBytes(parsedIdmsData)) {
                            wipe(parsedIdmsData);
                            throw new AuthException(
                                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Invalid idmsdata header characters in GSA spd");
                        }
                    }
                } else if (rawIdmsData instanceof byte[] b) {
                    if (b.length == 0) {
                        parsedIdmsData = null;
                    } else if (b.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                            || !isPrintableAsciiHeaderBytes(b)) {
                        throw new AuthException(
                                AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Invalid idmsdata header characters in GSA spd");
                    } else {
                        parsedIdmsData = b.clone();
                    }
                } else {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Unexpected plist type for idmsdata in GSA spd");
                }
                if (parsedIdmsData != null) {
                    replaceBytesField(target.idmsDataUtf8, parsedIdmsData, v -> target.idmsDataUtf8 = v);
                }
            }

            Object rawTokens = spd.get("t");
            if (rawTokens instanceof Map<?, ?> tokensMap) {
                mergePlistTokenMapInto(tokensMap, target);
            }
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(parsedSpd);
        }
    }

    private static void mergePlistTokenMapInto(Map<?, ?> tokensMap, HarvestedData target)
            throws AuthException {
        for (Map.Entry<?, ?> entry : tokensMap.entrySet()) {
            if (!(entry.getKey() instanceof String appName) || appName.isEmpty()
                    || appName.length() > AppleAccountVaultCodec.MAX_TOKEN_NAME_LEN) {
                continue;
            }
            if (!(entry.getValue() instanceof Map<?, ?> tokenDict)) {
                continue;
            }
            byte[] tokenVal = extractUtf8OrBytes(tokenDict.get("token"));
            if (tokenVal == null || tokenVal.length == 0) {
                wipe(tokenVal);
                continue;
            }
            Long lifetime = extractExactLong(tokenDict.get("duration"));
            if (lifetime == null) {
                lifetime = extractExactLong(tokenDict.get("lifetime"));
            }
            Long cts = extractExactLong(tokenDict.get("cts"));
            if (cts == null) {
                cts = extractExactLong(tokenDict.get("expiry"));
            }
            try {
                putServiceTokenInto(target, appName,
                        new AppleAccountVaultCodec.TokenEntry(tokenVal, lifetime, cts));
            } finally {
                wipe(tokenVal);
            }
        }
    }

    private static void harvestContinuationHeadersOnlyInto(
            AppleGsaHttpClient.HttpResponse resp, HarvestedData target) {
        for (Map.Entry<String, List<String>> entry : resp.headersLower().entrySet()) {
            String lower = entry.getKey();
            if (lower.startsWith("x-apple-i-cont") && !entry.getValue().isEmpty()) {
                storeContinuationHeaderInto(
                        target, resp.originalHeaderName(lower), lower, entry.getValue().get(0));
            }
        }
        String idmsHeader = resp.firstHeader("X-Apple-I-IdMS-Data");
        byte[] idmsBytes = encodeBoundedAsciiHeaderUtf8(idmsHeader);
        if (idmsBytes != null) {
            replaceBytesField(target.idmsDataUtf8, idmsBytes, v -> target.idmsDataUtf8 = v);
        }
    }

    /**
     * Harvests all binary-verified iOS 26.2 post-2FA HTTP response headers directly into a wipeable
     * {@link HarvestedData} bundle without re-running SRP {@code complete}.
     */
    private static void harvestResponseHeadersInto(
            AppleGsaHttpClient.HttpResponse resp, HarvestedData target) throws AuthException {
        harvestContinuationHeadersOnlyInto(resp, target);

        String identityTokenHdr = resp.firstHeader("X-Apple-Identity-Token");
        if (identityTokenHdr != null && !identityTokenHdr.isEmpty()) {
            ParsedColonToken parsed = decodeColonToken(identityTokenHdr);
            if (parsed != null) {
                replaceBytesField(target.gsIdmsTokenUtf8, parsed.valueUtf8, v -> target.gsIdmsTokenUtf8 = v);
            }
        }

        String sessionKeyHdr = resp.firstHeader("X-Apple-Session-Key");
        if (sessionKeyHdr != null && !sessionKeyHdr.isEmpty()) {
            byte[] sk = decodeBase64Bounded(sessionKeyHdr, 64);
            if (sk != null) {
                if (sk.length == AppleGsaSrpClient.SESSION_KEY_LEN) {
                    replaceBytesField(target.sessionKeySk, sk, v -> target.sessionKeySk = v);
                } else {
                    wipe(sk);
                }
            }
        }

        String encSessionKeyHdr = resp.firstHeader("X-Apple-Encrypted-Session-Key");
        if (encSessionKeyHdr != null && !encSessionKeyHdr.isEmpty()) {
            byte[] encSk = decodeBase64Bounded(encSessionKeyHdr, AppleAccountVaultCodec.MAX_FIELD_BYTES);
            if (encSk != null && encSk.length > 0) {
                replaceBytesField(target.encryptedSessionKey, encSk, v -> target.encryptedSessionKey = v);
            } else {
                wipe(encSk);
            }
        }

        String petHdr = resp.firstHeader("X-Apple-PE-Token");
        if (petHdr != null && !petHdr.isEmpty()) {
            ParsedColonToken parsed = decodeColonToken(petHdr);
            if (parsed != null) {
                replaceBytesField(target.petTokenUtf8, parsed.valueUtf8, v -> target.petTokenUtf8 = v);
            }
        }

        String hbHdr = resp.firstHeader("X-Apple-HB-Token");
        if (hbHdr != null && !hbHdr.isEmpty()) {
            ParsedColonToken parsed = decodeColonToken(hbHdr);
            if (parsed != null) {
                replaceBytesField(target.hbTokenUtf8, parsed.valueUtf8, v -> target.hbTokenUtf8 = v);
            }
        }

        String slHdr = resp.firstHeader("X-Apple-SL-Token");
        if (slHdr != null && !slHdr.isEmpty()) {
            ParsedColonToken parsed = decodeColonToken(slHdr);
            if (parsed != null) {
                replaceBytesField(target.shortLivedTokenUtf8, parsed.valueUtf8,
                        v -> target.shortLivedTokenUtf8 = v);
            }
        }

        List<String> gsTokenHeaders = resp.headerValues("X-Apple-GS-Token");
        for (int i = 0; i < gsTokenHeaders.size(); i++) {
            String rawHeader = gsTokenHeaders.get(i);
            if (rawHeader == null || rawHeader.isEmpty()) {
                continue;
            }
            int start = 0;
            while (start <= rawHeader.length()) {
                int comma = rawHeader.indexOf(',', start);
                int end = comma < 0 ? rawHeader.length() : comma;
                String item = trimAsciiWhitespace(rawHeader, start, end);
                if (!item.isEmpty()) {
                    ParsedColonToken parsed = decodeColonToken(item);
                    if (parsed != null) {
                        try {
                            putServiceTokenInto(
                                    target,
                                    parsed.name,
                                    new AppleAccountVaultCodec.TokenEntry(
                                            parsed.valueUtf8, parsed.lifetimeSeconds, parsed.creationTimeMs));
                        } finally {
                            wipe(parsed.valueUtf8);
                        }
                    }
                }
                if (comma < 0) {
                    break;
                }
                start = comma + 1;
            }
        }

        String ckHdr = resp.firstHeader("X-Apple-I-CK");
        if (ckHdr != null && !ckHdr.isEmpty()) {
            byte[] ckVal = decodeIdmsToken(ckHdr);
            if (ckVal != null && ckVal.length > 0) {
                replaceBytesField(target.continuationKeyUtf8, ckVal, v -> target.continuationKeyUtf8 = v);
            } else {
                wipe(ckVal);
            }
        }

        String prkHdr = resp.firstHeader("X-Apple-I-PRK");
        if (prkHdr != null && !prkHdr.isEmpty()) {
            byte[] prkVal = decodeIdmsToken(prkHdr);
            if (prkVal != null && prkVal.length > 0) {
                replaceBytesField(target.passwordResetKeyUtf8, prkVal, v -> target.passwordResetKeyUtf8 = v);
            } else {
                wipe(prkVal);
            }
        }

        byte[] acctNameBytes = encodeBoundedResponseHeaderUtf8(resp.firstHeader("X-Apple-I-Account-Name"));
        if (acctNameBytes != null) {
            replaceBytesField(target.appleIdUtf8, acctNameBytes, v -> target.appleIdUtf8 = v);
        }

        byte[] altIdBytes = encodeBoundedResponseHeaderUtf8(resp.firstHeader("X-Apple-Alternate-Id"));
        if (altIdBytes != null) {
            replaceBytesField(target.altDsidUtf8, altIdBytes, v -> target.altDsidUtf8 = v);
        }

        byte[] dsidBytes = encodeBoundedResponseHeaderUtf8(resp.firstHeader("X-Apple-DSID"));
        if (dsidBytes != null) {
            replaceBytesField(target.dsidUtf8, dsidBytes, v -> target.dsidUtf8 = v);
        }

        String authTypeHdr = resp.firstHeader("X-Apple-AK-Auth-Type");
        if (authTypeHdr != null && !authTypeHdr.isEmpty()) {
            String sanitized = sanitizeAuthType(authTypeHdr);
            if (sanitized != null) {
                target.authType = sanitized;
            }
        }
    }

    private record ParsedColonToken(
            String name, byte[] valueUtf8, Long lifetimeSeconds, Long creationTimeMs) { }

    /**
     * Decodes a Base64 header encoding {@code name:value[:lifetime:cts]} directly from raw UTF-8
     * bytes so secret token values are never allocated as Java {@link String}s.
     */
    private static ParsedColonToken decodeColonToken(String base64Value) {
        byte[] decoded = decodeBase64Bounded(base64Value, AppleAccountVaultCodec.MAX_FIELD_BYTES * 2);
        if (decoded == null || decoded.length < 3) {
            wipe(decoded);
            return null;
        }
        try {
            int colon0 = indexOfByte(decoded, (byte) ':', 0, decoded.length);
            if (colon0 <= 0 || colon0 >= decoded.length - 1) {
                return null;
            }
            String name = new String(decoded, 0, colon0, StandardCharsets.UTF_8);
            if (name.isEmpty() || name.length() > AppleAccountVaultCodec.MAX_TOKEN_NAME_LEN
                    || BridgeCodecSupport.hasControlChar(name)) {
                return null;
            }
            int colon1 = indexOfByte(decoded, (byte) ':', colon0 + 1, decoded.length);
            int valEnd = colon1 < 0 ? decoded.length : colon1;
            if (valEnd <= colon0 + 1 || (valEnd - (colon0 + 1)) > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return null;
            }
            byte[] valueBytes = Arrays.copyOfRange(decoded, colon0 + 1, valEnd);
            Long lifetime = null;
            Long cts = null;
            if (colon1 >= 0 && colon1 + 1 < decoded.length) {
                int colon2 = indexOfByte(decoded, (byte) ':', colon1 + 1, decoded.length);
                int ltEnd = colon2 < 0 ? decoded.length : colon2;
                lifetime = parseOptionalAsciiLong(decoded, colon1 + 1, ltEnd);
                if (colon2 >= 0 && colon2 + 1 < decoded.length) {
                    cts = parseOptionalAsciiLong(decoded, colon2 + 1, decoded.length);
                }
            }
            return new ParsedColonToken(name, valueBytes, lifetime, cts);
        } finally {
            wipe(decoded);
        }
    }

    /**
     * Decodes a Base64 IdMS key header ({@code value[:cts]}) directly into a wipeable {@code byte[]}.
     */
    private static byte[] decodeIdmsToken(String base64Value) {
        byte[] decoded = decodeBase64Bounded(base64Value, AppleAccountVaultCodec.MAX_FIELD_BYTES * 2);
        if (decoded == null || decoded.length == 0) {
            wipe(decoded);
            return null;
        }
        try {
            int colon0 = indexOfByte(decoded, (byte) ':', 0, decoded.length);
            int valEnd = colon0 < 0 ? decoded.length : colon0;
            if (valEnd <= 0 || valEnd > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return null;
            }
            return Arrays.copyOfRange(decoded, 0, valEnd);
        } finally {
            wipe(decoded);
        }
    }

    // -------------------------------------------------------------------------
    // Utility Helpers
    // -------------------------------------------------------------------------

    private URI resolveSecondaryAuthUriLocked() throws AuthException {
        if (urlBag != null) {
            if (secondaryActionBagKey != null) {
                if (urlBag.wasKeyRejected(secondaryActionBagKey)) {
                    throw new AuthException(
                            AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Blocked non-Apple URL for secondary auth bag key");
                }
                URI primary = urlBag.resolveKey(secondaryActionBagKey);
                if (primary != null) {
                    return primary;
                }
            }
            URI trusted = urlBag.resolveKey("trustedDevices");
            if (trusted != null) {
                return trusted;
            }
            return urlBag.secondaryAuthUrl();
        }
        return AppleGsaHttpClient.DEFAULT_TRUSTED_DEVICES_URI;
    }

    private static List<TrustedPhoneNumber> parseTrustedPhoneNumbers(Map<?, ?> jsonMap) {
        Object rawList = jsonMap.get("trustedPhoneNumbers");
        if (!(rawList instanceof List<?> items) || items.isEmpty()) {
            return List.of();
        }
        List<TrustedPhoneNumber> result = new ArrayList<>();
        int limit = Math.min(items.size(), 32);
        for (int i = 0; i < limit; i++) {
            Object item = items.get(i);
            if (!(item instanceof Map<?, ?> phoneMap)) {
                continue;
            }
            Long parsedId = parseFlexibleIntegralLong(phoneMap.get("id"));
            if (parsedId == null || parsedId.longValue() < 0L || parsedId.longValue() > Integer.MAX_VALUE) {
                continue;
            }
            String display = null;
            if (phoneMap.get("numberWithDialCode") instanceof String s && !s.isEmpty()) {
                display = s;
            } else if (phoneMap.get("obfuscatedNumber") instanceof String s && !s.isEmpty()) {
                display = s;
            }
            String pushMode = phoneMap.get("pushMode") instanceof String s ? s : "sms";
            result.add(new TrustedPhoneNumber(parsedId.intValue(), display, pushMode));
        }
        return Collections.unmodifiableList(result);
    }

    private Object parsePlistBody(AppleGsaHttpClient.HttpResponse resp) throws IOException {
        byte[] body = resp.body();
        try {
            return BoundedXmlPlistParser.parseXmlOrBinaryPlist(
                    body, MAX_PLIST_BYTES, MAX_PLIST_DEPTH, MAX_PLIST_NODES);
        } finally {
            wipe(body);
        }
    }

    private static Map<?, ?> requireResponseDict(Object parsed) throws AuthException {
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "GSA plist root is not a dictionary");
        }
        Object respObj = root.get("Response");
        if (!(respObj instanceof Map<?, ?> respMap)) {
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "GSA plist is missing Response dictionary");
        }
        return respMap;
    }

    private static void putServiceTokenInto(
            HarvestedData target, String name, AppleAccountVaultCodec.TokenEntry entry)
            throws AuthException {
        if (!AppleAccountVaultCodec.isValidTokenName(name)) {
            entry.destroy();
            return;
        }
        if (!target.serviceTokens.containsKey(name)
                && target.serviceTokens.size() >= AppleAccountVaultCodec.MAX_SERVICE_TOKENS) {
            entry.destroy();
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Service token count exceeds vault limit");
        }
        AppleAccountVaultCodec.TokenEntry old = target.serviceTokens.put(name, entry);
        if (old != null) {
            old.destroy();
        }
    }

    private static void storeContinuationHeaderInto(
            HarvestedData target, String originalName, String lowerKey, String value) {
        String headerName = (originalName != null && !originalName.isEmpty()) ? originalName : lowerKey;
        if (!isValidHttpHeaderName(headerName)) {
            return;
        }
        byte[] utf8 = encodeBoundedAsciiHeaderUtf8(value);
        if (utf8 == null) {
            return;
        }
        if (!target.continuationHeaders.containsKey(lowerKey)
                && target.continuationHeaders.size() >= MAX_CONTINUATION_HEADERS) {
            wipe(utf8);
            return;
        }
        ContinuationHeader old = target.continuationHeaders.put(
                lowerKey, new ContinuationHeader(headerName, utf8));
        if (old != null) {
            old.wipeValue();
        }
    }

    private void clearSessionTokensOnlyLocked() {
        secondaryActionBagKey = null;
        authType = null;
        updatedAtEpochMs = 0L;
        sessionCookieIsString = false;
        replaceBytesField(appleIdUtf8, null, v -> appleIdUtf8 = v);
        replaceBytesField(altDsidUtf8, null, v -> altDsidUtf8 = v);
        replaceBytesField(dsidUtf8, null, v -> dsidUtf8 = v);
        replaceBytesField(gsIdmsTokenUtf8, null, v -> gsIdmsTokenUtf8 = v);
        replaceBytesField(sessionKeySk, null, v -> sessionKeySk = v);
        replaceBytesField(encryptedSessionKey, null, v -> encryptedSessionKey = v);
        replaceBytesField(sessionCookieC, null, v -> sessionCookieC = v);
        replaceBytesField(petTokenUtf8, null, v -> petTokenUtf8 = v);
        replaceBytesField(hbTokenUtf8, null, v -> hbTokenUtf8 = v);
        replaceBytesField(shortLivedTokenUtf8, null, v -> shortLivedTokenUtf8 = v);
        replaceBytesField(continuationKeyUtf8, null, v -> continuationKeyUtf8 = v);
        replaceBytesField(passwordResetKeyUtf8, null, v -> passwordResetKeyUtf8 = v);
        replaceBytesField(idmsDataUtf8, null, v -> idmsDataUtf8 = v);
        for (AppleAccountVaultCodec.TokenEntry entry : serviceTokens.values()) {
            entry.destroy();
        }
        serviceTokens.clear();
        for (ContinuationHeader cont : continuationHeaders.values()) {
            cont.wipeValue();
        }
        continuationHeaders.clear();
    }

    @FunctionalInterface
    private interface BytesSetter {
        void set(byte[] value);
    }

    private static void replaceBytesField(byte[] current, byte[] next, BytesSetter setter) {
        if (current != null) {
            Arrays.fill(current, (byte) 0);
        }
        setter.set(next);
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

    private static void validateSixDigitCode(char[] code) {
        if (code == null || code.length != 6) {
            throw new IllegalArgumentException("Second-factor code must be exactly 6 ASCII digits");
        }
        for (int i = 0; i < 6; i++) {
            char c = code[i];
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("Second-factor code must contain only ASCII digits");
            }
        }
    }

    private static byte[] computeUpperSha256HexUtf8(byte[] input) {
        byte[] digest = DurableFileIo.newSha256().digest(input);
        try {
            byte[] hex = new byte[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                hex[i * 2] = (byte) UPPER_HEX[v >>> 4];
                hex[i * 2 + 1] = (byte) UPPER_HEX[v & 0x0F];
            }
            return hex;
        } finally {
            wipe(digest);
        }
    }

    private static byte[] encodeCharsUtf8(char[] chars) {
        ByteBuffer encoded = null;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(chars));
            byte[] out = new byte[encoded.remaining()];
            encoded.get(out);
            return out;
        } catch (CharacterCodingException bad) {
            throw new IllegalArgumentException("Invalid UTF-16 characters", bad);
        } finally {
            if (encoded != null && encoded.hasArray()) {
                Arrays.fill(encoded.array(), (byte) 0);
            }
        }
    }

    private static byte[] extractUtf8OrBytes(Object value) {
        if (value instanceof String s && !s.isEmpty()) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            if (utf8.length <= AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return utf8;
            }
            wipe(utf8);
        } else if (value instanceof byte[] b && b.length > 0
                && b.length <= AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            return b.clone();
        }
        return null;
    }

    private static byte[] decodeBase64Bounded(String raw, int maxDecodedBytes) {
        String trimmed = trimAsciiWhitespace(raw, 0, raw.length());
        if (trimmed.isEmpty() || trimmed.length() > ((maxDecodedBytes + 2) / 3) * 4 + 8) {
            return null;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(trimmed);
            if (decoded.length > maxDecodedBytes) {
                wipe(decoded);
                return null;
            }
            return decoded;
        } catch (IllegalArgumentException bad) {
            return null;
        }
    }

    private static int indexOfByte(byte[] data, byte target, int from, int end) {
        for (int i = from; i < end; i++) {
            if (data[i] == target) {
                return i;
            }
        }
        return -1;
    }

    private static Long parseOptionalAsciiLong(byte[] data, int start, int end) {
        if (start >= end || (end - start) > 20) {
            return null;
        }
        String text = new String(data, start, end - start, StandardCharsets.US_ASCII).trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Long extractExactLong(Object raw) {
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Integer i) {
            return Long.valueOf(i.longValue());
        }
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isFinite(d)
                    && Math.rint(d) == d
                    && d >= -(double) BridgeCodecSupport.MAX_SAFE_JSON_INT
                    && d <= (double) BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                return Long.valueOf((long) d);
            }
        }
        return null;
    }

    private static Integer extractExactInt(Object raw) {
        Long l = extractExactLong(raw);
        if (l == null || l.longValue() < Integer.MIN_VALUE || l.longValue() > Integer.MAX_VALUE) {
            return null;
        }
        return Integer.valueOf((int) l.longValue());
    }

    /**
     * Parses integral JSON/plist fields (such as {@code serviceErrors[].code},
     * {@code trustedPhoneNumbers[].id}, and status {@code ec}/{@code sec}) accepting BOTH exact
     * integral {@link Number}s and decimal {@link String}s.
     */
    private static Long parseFlexibleIntegralLong(Object raw) {
        Long exact = extractExactLong(raw);
        if (exact != null) {
            return exact;
        }
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if (!trimmed.isEmpty() && trimmed.length() <= 20) {
                try {
                    return Long.valueOf(trimmed);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String trimAsciiWhitespace(String text, int start, int end) {
        int s = start;
        int e = end;
        while (s < e && isAsciiWhitespace(text.charAt(s))) {
            s++;
        }
        while (e > s && isAsciiWhitespace(text.charAt(e - 1))) {
            e--;
        }
        return text.substring(s, e);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static boolean isPrintableAsciiHeaderBytes(byte[] bytes) {
        if (bytes == null) {
            return false;
        }
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            if (b < 0x20 || b > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPrintableAsciiHeaderString(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidHttpHeaderName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_HEADER_NAME_LEN) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == ':') {
                return false;
            }
        }
        return true;
    }

    private static String decodeStrictHeaderAscii(byte[] bytes, String label) throws AuthException {
        if (bytes == null || bytes.length == 0 || !isPrintableAsciiHeaderBytes(bytes)) {
            throw new AuthException(
                    AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Invalid HTTP header bytes for " + label);
        }
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static byte[] encodeBoundedAsciiHeaderUtf8(String value) {
        if (value == null || value.isEmpty() || value.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            return null;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                || !isPrintableAsciiHeaderString(value)
                || !isPrintableAsciiHeaderBytes(utf8)) {
            wipe(utf8);
            return null;
        }
        return utf8;
    }

    private static byte[] encodeBoundedResponseHeaderUtf8(String value) {
        if (value == null || value.isEmpty() || value.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES
                || BridgeCodecSupport.hasControlChar(value)) {
            return null;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            wipe(utf8);
            return null;
        }
        return utf8;
    }

    private static String sanitizeHeaderText(String text, int maxLen) {
        if (text == null || text.isEmpty() || text.length() > maxLen
                || !isPrintableAsciiHeaderString(text)) {
            throw new IllegalArgumentException("Invalid GSA header configuration text");
        }
        return text;
    }

    private static String sanitizeAuthType(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty() || lower.length() > AppleAccountVaultCodec.MAX_ENUM_TEXT_LEN) {
            return null;
        }
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.';
            if (!ok) {
                return null;
            }
        }
        return lower;
    }

    private static String sanitizeDisplayText(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String sanitizeTokenLabel(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "sms";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > maxLen || BridgeCodecSupport.hasControlChar(trimmed)) {
            return "sms";
        }
        return trimmed;
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
