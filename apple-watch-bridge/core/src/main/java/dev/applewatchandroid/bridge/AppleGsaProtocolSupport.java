package dev.applewatchandroid.bridge;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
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
import java.util.function.BiConsumer;

/**
 * Pure GSA protocol status/error mapping, trusted-phone parsing, server-clock offset computation,
 * and AuthKit HTTP header / {@code cpd} builders backing {@link AppleGsaAuthSession}.
 * Strictly Android API 33 compatible.
 */
final class AppleGsaProtocolSupport {
    static final int MAX_PLIST_BYTES = 512 * 1024;
    static final int MAX_JSON_BYTES = 64 * 1024;
    static final int MAX_PLIST_DEPTH = 16;
    static final int MAX_PLIST_NODES = 4096;
    private static final long MAX_CLOCK_OFFSET_MS = 10L * 365L * 24L * 3600L * 1000L;

    private static final char[] UPPER_HEX = "0123456789ABCDEF".toCharArray();
    private static final DateTimeFormatter APPLE_CLIENT_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private AppleGsaProtocolSupport() {
    }

    // -------------------------------------------------------------------------
    // AuthKit Headers & CPD Builders
    // -------------------------------------------------------------------------

    static void validateAnisetteHeaderBytes(WatchAnisetteCodec.AnisetteData data)
            throws AppleGsaAuthSession.AuthException {
        byte[] otp = data.oneTimePasswordUtf8();
        byte[] mid = data.machineIdUtf8();
        try {
            if (otp == null || otp.length == 0
                    || !AppleGsaResponseHarvester.isPrintableAsciiHeaderBytes(otp)) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Anisette oneTimePassword contains invalid HTTP header bytes");
            }
            if (mid == null || mid.length == 0
                    || !AppleGsaResponseHarvester.isPrintableAsciiHeaderBytes(mid)) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                        "Anisette machineId contains invalid HTTP header bytes");
            }
        } finally {
            BridgeCodecSupport.wipe(otp);
            BridgeCodecSupport.wipe(mid);
        }
    }

    @FunctionalInterface
    private interface HeaderSink {
        void putString(String key, String value);
    }

    private static void populateCommonAnisetteFields(
            byte[] localDeviceUuidUtf8,
            byte[] localUserUuidHashUpperHexUtf8,
            WatchAccountsInfoCodec.WatchAkDevice watchDevice,
            WatchAnisetteCodec.AnisetteData primaryAnisette,
            WatchAnisetteCodec.AnisetteData proxiedWatchAnisette,
            String companionClientInfo,
            String locale,
            String timeZone,
            long adjustedClientTimeMs,
            HeaderSink stringSink,
            BiConsumer<String, Boolean> flagSink) throws AppleGsaAuthSession.AuthException {
        byte[] primaryOtp = primaryAnisette.oneTimePasswordUtf8();
        byte[] primaryMid = primaryAnisette.machineIdUtf8();
        try {
            stringSink.putString("X-Apple-I-MD",
                    AppleGsaResponseHarvester.decodeStrictHeaderAscii(primaryOtp, "X-Apple-I-MD"));
            stringSink.putString("X-Apple-I-MD-M",
                    AppleGsaResponseHarvester.decodeStrictHeaderAscii(primaryMid, "X-Apple-I-MD-M"));
        } finally {
            BridgeCodecSupport.wipe(primaryOtp);
            BridgeCodecSupport.wipe(primaryMid);
        }
        stringSink.putString("X-Apple-I-MD-RINFO", primaryAnisette.routingInfoUnsignedString());
        stringSink.putString("X-Apple-I-MD-LU", AppleGsaResponseHarvester.decodeStrictHeaderAscii(
                localUserUuidHashUpperHexUtf8, "X-Apple-I-MD-LU"));
        stringSink.putString("X-MMe-Client-Info", companionClientInfo);
        stringSink.putString("X-Mme-Device-Id", AppleGsaResponseHarvester.decodeStrictHeaderAscii(
                localDeviceUuidUtf8, "X-Mme-Device-Id"));
        stringSink.putString("X-Apple-I-Client-Time", formatClientTime(adjustedClientTimeMs));
        stringSink.putString("X-Apple-I-TimeZone", timeZone);
        stringSink.putString("X-Apple-I-Locale", locale);

        if (watchDevice != null && proxiedWatchAnisette != null) {
            byte[] pOtp = proxiedWatchAnisette.oneTimePasswordUtf8();
            byte[] pMid = proxiedWatchAnisette.machineIdUtf8();
            byte[] pClientInfo = watchDevice.serverFriendlyDescriptionUtf8();
            byte[] pDeviceId = watchDevice.uniqueDeviceIdentifierUtf8();
            try {
                stringSink.putString("X-Apple-I-Proxied-MD",
                        AppleGsaResponseHarvester.decodeStrictHeaderAscii(pOtp, "X-Apple-I-Proxied-MD"));
                stringSink.putString("X-Apple-I-Proxied-MD-M",
                        AppleGsaResponseHarvester.decodeStrictHeaderAscii(pMid, "X-Apple-I-Proxied-MD-M"));
                stringSink.putString("X-Apple-I-Proxied-MD-RINFO",
                        proxiedWatchAnisette.routingInfoUnsignedString());
                if (pClientInfo != null && pClientInfo.length > 0) {
                    stringSink.putString("X-MMe-Proxied-Client-Info",
                            AppleGsaResponseHarvester.decodeStrictHeaderAscii(
                                    pClientInfo, "X-MMe-Proxied-Client-Info"));
                }
                if (pDeviceId != null && pDeviceId.length > 0) {
                    stringSink.putString("X-Mme-Proxied-Device-Id",
                            AppleGsaResponseHarvester.decodeStrictHeaderAscii(
                                    pDeviceId, "X-Mme-Proxied-Device-Id"));
                }
                flagSink.accept("X-Apple-I-Proxied-ICSCREC", Boolean.TRUE);
                flagSink.accept("X-Apple-I-Proxied-PRK-Gen", Boolean.TRUE);
            } finally {
                BridgeCodecSupport.wipe(pOtp);
                BridgeCodecSupport.wipe(pMid);
                BridgeCodecSupport.wipe(pClientInfo);
                BridgeCodecSupport.wipe(pDeviceId);
            }
        }
    }

    static String formatAcceptLanguageHeader(String locale) {
        if (locale == null) {
            return "en-us";
        }
        String trimmed = locale.trim();
        int cut = trimmed.length();
        int dot = trimmed.indexOf('.');
        if (dot >= 0 && dot < cut) {
            cut = dot;
        }
        int at = trimmed.indexOf('@');
        if (at >= 0 && at < cut) {
            cut = at;
        }
        String base = trimmed.substring(0, cut).replace('_', '-').toLowerCase(Locale.ROOT);
        int len = base.length();
        if (len < 1 || len > 64) {
            return "en-us";
        }
        if (base.charAt(0) == '-' || base.charAt(len - 1) == '-') {
            return "en-us";
        }
        char prev = 0;
        for (int i = 0; i < len; i++) {
            char c = base.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-';
            if (!ok || (c == '-' && prev == '-')) {
                return "en-us";
            }
            prev = c;
        }
        return base;
    }

    static Map<String, List<String>> buildAuthKitHeaders(
            byte[] localDeviceUuidUtf8,
            byte[] localUserUuidHashUpperHexUtf8,
            WatchAccountsInfoCodec.WatchAkDevice watchDevice,
            byte[] altDsidUtf8,
            byte[] gsIdmsTokenUtf8,
            byte[] idmsDataUtf8,
            Map<String, AppleGsaResponseHarvester.ContinuationHeader> continuationHeaders,
            WatchAnisetteCodec.AnisetteData primaryAnisette,
            WatchAnisetteCodec.AnisetteData proxiedWatchAnisette,
            String companionClientInfo,
            String locale,
            String timeZone,
            long adjustedClientTimeMs,
            boolean includeIdentityAndContinuation) throws AppleGsaAuthSession.AuthException {
        LinkedHashMap<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("User-Agent", List.of(AppleGsaHttpClient.APPLE_AUTHKIT_USER_AGENT));
        headers.put("Accept-Language", List.of(formatAcceptLanguageHeader(locale)));
        populateCommonAnisetteFields(
                localDeviceUuidUtf8,
                localUserUuidHashUpperHexUtf8,
                watchDevice,
                primaryAnisette,
                proxiedWatchAnisette,
                companionClientInfo,
                locale,
                timeZone,
                adjustedClientTimeMs,
                (k, v) -> headers.put(k, List.of(v)),
                (k, v) -> headers.put(k, List.of(v.booleanValue() ? "true" : "false")));

        if (includeIdentityAndContinuation) {
            headers.put("X-Apple-I-TimeZone-Offset",
                    List.of(formatTimeZoneOffsetSeconds(timeZone, adjustedClientTimeMs)));
            headers.put("X-Apple-I-PRK-Gen", List.of("true"));
            headers.put("X-Apple-I-ICSCREC", List.of("true"));
            headers.put("X-Apple-Identity-Token",
                    List.of(buildIdentityTokenHeaderValue(altDsidUtf8, gsIdmsTokenUtf8)));
            for (AppleGsaResponseHarvester.ContinuationHeader cont : continuationHeaders.values()) {
                if (!AppleGsaResponseHarvester.isValidHttpHeaderName(cont.originalName())) {
                    throw new AppleGsaAuthSession.AuthException(
                            AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Invalid continuation HTTP header name");
                }
                headers.put(cont.originalName(), List.of(
                        AppleGsaResponseHarvester.decodeStrictHeaderAscii(cont.valueUtf8(), "X-Apple-I-Cont")));
            }
            if (idmsDataUtf8 != null && idmsDataUtf8.length > 0) {
                headers.put("X-Apple-I-IdMS-Data", List.of(
                        AppleGsaResponseHarvester.decodeStrictHeaderAscii(idmsDataUtf8, "X-Apple-I-IdMS-Data")));
            }
        }
        return headers;
    }

    static Map<String, Object> buildCpd(
            byte[] localDeviceUuidUtf8,
            byte[] localUserUuidHashUpperHexUtf8,
            WatchAccountsInfoCodec.WatchAkDevice watchDevice,
            WatchAnisetteCodec.AnisetteData primaryAnisette,
            WatchAnisetteCodec.AnisetteData proxiedWatchAnisette,
            String companionClientInfo,
            String locale,
            String timeZone,
            long adjustedClientTimeMs) throws AppleGsaAuthSession.AuthException {
        LinkedHashMap<String, Object> cpd = new LinkedHashMap<>();
        cpd.put("bootstrap", Boolean.TRUE);
        cpd.put("icscrec", Boolean.TRUE);
        cpd.put("pbe", Boolean.FALSE);
        cpd.put("prkgen", Boolean.TRUE);
        populateCommonAnisetteFields(
                localDeviceUuidUtf8,
                localUserUuidHashUpperHexUtf8,
                watchDevice,
                primaryAnisette,
                proxiedWatchAnisette,
                companionClientInfo,
                locale,
                timeZone,
                adjustedClientTimeMs,
                cpd::put,
                cpd::put);
        return cpd;
    }

    static String buildIdentityTokenHeaderValue(byte[] altDsid, byte[] gsIdmsToken)
            throws AppleGsaAuthSession.AuthException {
        if (altDsid == null || altDsid.length == 0
                || gsIdmsToken == null || gsIdmsToken.length == 0) {
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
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
            BridgeCodecSupport.wipe(combined);
            BridgeCodecSupport.wipe(encoded);
        }
    }

    static String formatClientTime(long adjustedMs) {
        return APPLE_CLIENT_TIME_FORMAT.format(Instant.ofEpochMilli(adjustedMs));
    }

    static String formatTimeZoneOffsetSeconds(String timeZone, long epochMs) {
        if (timeZone == null) {
            return "0";
        }
        String trimmed = timeZone.trim();
        if (trimmed.isEmpty()) {
            return "0";
        }
        try {
            ZoneId zone = ZoneId.of(trimmed, ZoneId.SHORT_IDS);
            return String.valueOf(zone.getRules().getOffset(Instant.ofEpochMilli(epochMs)).getTotalSeconds());
        } catch (DateTimeException ignored) {
            return "0";
        }
    }

    static String normalizeAkAction(String raw) {
        if (raw == null) {
            return "none";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "complete",
                    "continue",
                    "cancel",
                    "teardown",
                    "read",
                    "delete",
                    "start-icsc",
                    "mk-validation" -> normalized;
            default -> "none";
        };
    }

    // -------------------------------------------------------------------------
    // Status Inspection, Error Mapping & Parsing Helpers
    // -------------------------------------------------------------------------

    static Map<?, ?> requireResponseDict(Object parsed) throws AppleGsaAuthSession.AuthException {
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "GSA plist root is not a dictionary");
        }
        Object respObj = root.get("Response");
        if (!(respObj instanceof Map<?, ?> respMap)) {
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "GSA plist is missing Response dictionary");
        }
        return respMap;
    }

    static Map<?, ?> resolveStatusSource(Map<?, ?> respMap, int httpStatus)
            throws AppleGsaAuthSession.AuthException {
        Object rawStatus = respMap.get("Status");
        if (rawStatus == null) {
            return respMap;
        }
        if (rawStatus instanceof Map<?, ?> statusMap) {
            return statusMap;
        }
        throw new AppleGsaAuthSession.AuthException(
                AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, httpStatus,
                "Unexpected GSA Status field type");
    }

    static void inspectNonRetryStatus(Map<?, ?> respMap, int httpStatus)
            throws AppleGsaAuthSession.AuthException {
        Map<?, ?> statusSource = resolveStatusSource(respMap, httpStatus);
        Integer hscObj = AppleGsaResponseHarvester.extractExactInt(statusSource.get("hsc"));
        Long ecObj = AppleGsaResponseHarvester.parseFlexibleIntegralLong(statusSource.get("ec"));
        Long secObj = AppleGsaResponseHarvester.parseFlexibleIntegralLong(statusSource.get("sec"));
        checkTerminalStatusErrors(hscObj, ecObj, secObj, httpStatus, false);
    }

    static void checkTerminalStatusErrors(
            Integer hscObj,
            Long ecObj,
            Long secObj,
            int httpStatus,
            boolean allowHsc409) throws AppleGsaAuthSession.AuthException {
        if (hscObj != null) {
            int hsc = hscObj.intValue();
            if (hsc == 433) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.ANISETTE_REPROVISIONING_REQUIRED,
                        ecObj, secObj, 433,
                        "Anisette reprovisioning required");
            }
            if (hsc == 434) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.ANISETTE_RESYNC_REQUIRED,
                        ecObj, secObj, 434,
                        "Anisette resync required");
            }
            if (hsc == 503) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF,
                        ecObj, secObj, 503,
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
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR,
                        ecObj, secObj, hscObj,
                        "Unexpected GSA status hsc=" + hsc);
            }
        }
        if (httpStatus < 200 || httpStatus >= 300) {
            throw new AppleGsaAuthSession.AuthException(
                    httpStatus == 503
                            ? AppleGsaAuthSession.AuthErrorCode.SERVER_BACKOFF
                            : AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR,
                    ecObj, secObj, httpStatus,
                    "GSA request failed with HTTP " + httpStatus);
        }
    }

    static Long computeServerClockOffsetMs(Object rawServerTime, long localWallClockMs) {
        if (rawServerTime == null) {
            return null;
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
        if (serverEpochMs == null) {
            return null;
        }
        long offset = serverEpochMs.longValue() - localWallClockMs;
        if (offset < -MAX_CLOCK_OFFSET_MS || offset > MAX_CLOCK_OFFSET_MS) {
            return null;
        }
        return Long.valueOf(offset);
    }

    static AppleGsaAuthSession.AuthException mapAppleError(long ec, Long sec, Integer hsc) {
        if (ec == -22406L || ec == -20101L || ec == -22407L) {
            return new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.INVALID_CREDENTIALS, ec, sec, hsc,
                    "Apple ID or password was rejected");
        }
        if (ec == -22411L) {
            return new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.INVALID_MASTER_TOKEN, ec, sec, hsc,
                    "Apple GSA master token is expired or invalid");
        }
        if (ec == -21669L) {
            return new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.INVALID_SECOND_FACTOR_CODE, ec, sec, hsc,
                    "Incorrect verification code");
        }
        return new AppleGsaAuthSession.AuthException(
                AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, ec, sec, hsc,
                "Apple GSA returned error code " + ec
                        + (sec != null ? (" (sub=" + sec + ")") : ""));
    }

    static void checkJsonServiceErrors(Map<?, ?> jsonMap, int httpStatus)
            throws AppleGsaAuthSession.AuthException {
        Object rawErrors = jsonMap.get("serviceErrors");
        if (!(rawErrors instanceof List<?> errors) || errors.isEmpty()) {
            return;
        }
        for (int i = 0; i < errors.size(); i++) {
            Object item = errors.get(i);
            if (!(item instanceof Map<?, ?> errMap)) {
                continue;
            }
            Long code = AppleGsaResponseHarvester.parseFlexibleIntegralLong(errMap.get("code"));
            if (code != null && code.longValue() != 0L) {
                throw mapAppleError(code.longValue(), null, httpStatus);
            }
        }
        if (httpStatus < 200 || httpStatus >= 300) {
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.SERVER_ERROR, null, null, httpStatus,
                    "Apple HSA2 service error (HTTP " + httpStatus + ")");
        }
    }

    static List<AppleGsaAuthSession.TrustedPhoneNumber> parseTrustedPhoneNumbers(Map<?, ?> jsonMap) {
        Object rawList = jsonMap.get("trustedPhoneNumbers");
        if (!(rawList instanceof List<?> items) || items.isEmpty()) {
            return List.of();
        }
        List<AppleGsaAuthSession.TrustedPhoneNumber> result = new ArrayList<>();
        int limit = Math.min(items.size(), 32);
        for (int i = 0; i < limit; i++) {
            Object item = items.get(i);
            if (!(item instanceof Map<?, ?> phoneMap)) {
                continue;
            }
            Long parsedId = AppleGsaResponseHarvester.parseFlexibleIntegralLong(phoneMap.get("id"));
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
            result.add(new AppleGsaAuthSession.TrustedPhoneNumber(parsedId.intValue(), display, pushMode));
        }
        return Collections.unmodifiableList(result);
    }

    // -------------------------------------------------------------------------
    // Cryptographic & Input Encoding Helpers
    // -------------------------------------------------------------------------

    static void validateSixDigitCode(char[] code) {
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

    static byte[] computeUpperSha256HexUtf8(byte[] input) {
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
            BridgeCodecSupport.wipe(digest);
        }
    }

    static byte[] encodeCharsUtf8(char[] chars) {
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
}
