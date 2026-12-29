package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Off-lock response harvesting, verified {@code spd} extraction, token parsing, and strict
 * ASCII/header validation helpers backing {@link AppleGsaAuthSession}.
 *
 * <p>All harvested credentials live inside wipeable {@link HarvestedData} buffers and are cleared
 * unconditionally on {@link HarvestedData#close()} or error. Strictly Android API 33 compatible.</p>
 */
final class AppleGsaResponseHarvester {
    static final int MAX_CONTINUATION_HEADERS = 16;
    private static final int MAX_HEADER_NAME_LEN = 128;

    private AppleGsaResponseHarvester() {
    }

    @FunctionalInterface
    interface BytesSetter {
        void set(byte[] value);
    }

    static void replaceBytesField(byte[] current, byte[] next, BytesSetter setter) {
        if (current != null) {
            Arrays.fill(current, (byte) 0);
        }
        setter.set(next);
    }

    record ContinuationHeader(String originalName, byte[] valueUtf8) {
        ContinuationHeader copy() {
            return new ContinuationHeader(originalName, valueUtf8.clone());
        }

        void wipeValue() {
            Arrays.fill(valueUtf8, (byte) 0);
        }
    }

    /**
     * Off-lock wipeable staging bundle for parsed {@code spd} payloads, {@code apptokens} payloads,
     * and harvested HTTP response headers. Committed atomically under {@code stateLock} only if the
     * session has not been closed and all validation checks succeed.
     */
    static final class HarvestedData implements AutoCloseable {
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
            BridgeCodecSupport.wipe(appleIdUtf8);
            appleIdUtf8 = null;
            BridgeCodecSupport.wipe(altDsidUtf8);
            altDsidUtf8 = null;
            BridgeCodecSupport.wipe(dsidUtf8);
            dsidUtf8 = null;
            BridgeCodecSupport.wipe(gsIdmsTokenUtf8);
            gsIdmsTokenUtf8 = null;
            BridgeCodecSupport.wipe(sessionKeySk);
            sessionKeySk = null;
            BridgeCodecSupport.wipe(encryptedSessionKey);
            encryptedSessionKey = null;
            BridgeCodecSupport.wipe(sessionCookieC);
            sessionCookieC = null;
            BridgeCodecSupport.wipe(petTokenUtf8);
            petTokenUtf8 = null;
            BridgeCodecSupport.wipe(hbTokenUtf8);
            hbTokenUtf8 = null;
            BridgeCodecSupport.wipe(shortLivedTokenUtf8);
            shortLivedTokenUtf8 = null;
            BridgeCodecSupport.wipe(continuationKeyUtf8);
            continuationKeyUtf8 = null;
            BridgeCodecSupport.wipe(passwordResetKeyUtf8);
            passwordResetKeyUtf8 = null;
            BridgeCodecSupport.wipe(idmsDataUtf8);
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

    // -------------------------------------------------------------------------
    // SPD Extraction & Post-2FA HTTP Response Header Harvesting
    // -------------------------------------------------------------------------

    static void extractVerifiedSpdInto(byte[] spdPlaintext, HarvestedData target) throws IOException {
        Object parsedSpd = BoundedXmlPlistParser.parseXmlOrBinaryPlistOrBareDict(
                spdPlaintext,
                AppleGsaSrpClient.MAX_SPD_BYTES,
                AppleGsaProtocolSupport.MAX_PLIST_DEPTH,
                2048);
        try {
            if (!(parsedSpd instanceof Map<?, ?> spd)) {
                throw new AppleGsaAuthSession.AuthException(
                        AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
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
                    throw new AppleGsaAuthSession.AuthException(
                            AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                            "Invalid sk length in GSA spd");
                }
                replaceBytesField(target.sessionKeySk, skBytes.clone(), v -> target.sessionKeySk = v);
            }

            Object rawCookie = spd.get("c");
            if (rawCookie != null) {
                if (rawCookie instanceof String cs) {
                    byte[] cBytes = cs.getBytes(StandardCharsets.UTF_8);
                    if (cBytes.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                        BridgeCodecSupport.wipe(cBytes);
                        throw new AppleGsaAuthSession.AuthException(
                                AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "GSA spd cookie c exceeds maximum byte size");
                    }
                    replaceBytesField(target.sessionCookieC, cBytes, v -> target.sessionCookieC = v);
                    target.sessionCookieIsString = Boolean.TRUE;
                } else if (rawCookie instanceof byte[] cb) {
                    if (cb.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                        throw new AppleGsaAuthSession.AuthException(
                                AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "GSA spd cookie c exceeds maximum byte size");
                    }
                    replaceBytesField(target.sessionCookieC, cb.clone(), v -> target.sessionCookieC = v);
                    target.sessionCookieIsString = Boolean.FALSE;
                } else {
                    throw new AppleGsaAuthSession.AuthException(
                            AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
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
                            BridgeCodecSupport.wipe(parsedIdmsData);
                            throw new AppleGsaAuthSession.AuthException(
                                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                    "Invalid idmsdata header characters in GSA spd");
                        }
                    }
                } else if (rawIdmsData instanceof byte[] b) {
                    if (b.length == 0) {
                        parsedIdmsData = null;
                    } else if (b.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                            || !isPrintableAsciiHeaderBytes(b)) {
                        throw new AppleGsaAuthSession.AuthException(
                                AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                                "Invalid idmsdata header characters in GSA spd");
                    } else {
                        parsedIdmsData = b.clone();
                    }
                } else {
                    throw new AppleGsaAuthSession.AuthException(
                            AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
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

    static void mergePlistTokenMapInto(Map<?, ?> tokensMap, HarvestedData target)
            throws AppleGsaAuthSession.AuthException {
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
                BridgeCodecSupport.wipe(tokenVal);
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
                BridgeCodecSupport.wipe(tokenVal);
            }
        }
    }

    static void harvestContinuationHeadersOnlyInto(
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
    static void harvestResponseHeadersInto(
            AppleGsaHttpClient.HttpResponse resp, HarvestedData target)
            throws AppleGsaAuthSession.AuthException {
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
                    BridgeCodecSupport.wipe(sk);
                }
            }
        }

        String encSessionKeyHdr = resp.firstHeader("X-Apple-Encrypted-Session-Key");
        if (encSessionKeyHdr != null && !encSessionKeyHdr.isEmpty()) {
            byte[] encSk = decodeBase64Bounded(encSessionKeyHdr, AppleAccountVaultCodec.MAX_FIELD_BYTES);
            if (encSk != null && encSk.length > 0) {
                replaceBytesField(target.encryptedSessionKey, encSk, v -> target.encryptedSessionKey = v);
            } else {
                BridgeCodecSupport.wipe(encSk);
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
                            BridgeCodecSupport.wipe(parsed.valueUtf8);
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
                BridgeCodecSupport.wipe(ckVal);
            }
        }

        String prkHdr = resp.firstHeader("X-Apple-I-PRK");
        if (prkHdr != null && !prkHdr.isEmpty()) {
            byte[] prkVal = decodeIdmsToken(prkHdr);
            if (prkVal != null && prkVal.length > 0) {
                replaceBytesField(target.passwordResetKeyUtf8, prkVal, v -> target.passwordResetKeyUtf8 = v);
            } else {
                BridgeCodecSupport.wipe(prkVal);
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

    record ParsedColonToken(
            String name, byte[] valueUtf8, Long lifetimeSeconds, Long creationTimeMs) { }

    /**
     * Decodes a Base64 header encoding {@code name:value[:lifetime:cts]} directly from raw UTF-8
     * bytes so secret token values are never allocated as Java {@link String}s.
     */
    static ParsedColonToken decodeColonToken(String base64Value) {
        byte[] decoded = decodeBase64Bounded(base64Value, AppleAccountVaultCodec.MAX_FIELD_BYTES * 2);
        if (decoded == null || decoded.length < 3) {
            BridgeCodecSupport.wipe(decoded);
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
            BridgeCodecSupport.wipe(decoded);
        }
    }

    /**
     * Decodes a Base64 IdMS key header ({@code value[:cts]}) directly into a wipeable {@code byte[]}.
     */
    static byte[] decodeIdmsToken(String base64Value) {
        byte[] decoded = decodeBase64Bounded(base64Value, AppleAccountVaultCodec.MAX_FIELD_BYTES * 2);
        if (decoded == null || decoded.length == 0) {
            BridgeCodecSupport.wipe(decoded);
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
            BridgeCodecSupport.wipe(decoded);
        }
    }

    static void putServiceTokenInto(
            HarvestedData target, String name, AppleAccountVaultCodec.TokenEntry entry)
            throws AppleGsaAuthSession.AuthException {
        if (!AppleAccountVaultCodec.isValidTokenName(name)) {
            entry.destroy();
            return;
        }
        if (!target.serviceTokens.containsKey(name)
                && target.serviceTokens.size() >= AppleAccountVaultCodec.MAX_SERVICE_TOKENS) {
            entry.destroy();
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Service token count exceeds vault limit");
        }
        AppleAccountVaultCodec.TokenEntry old = target.serviceTokens.put(name, entry);
        if (old != null) {
            old.destroy();
        }
    }

    static void storeContinuationHeaderInto(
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
            BridgeCodecSupport.wipe(utf8);
            return;
        }
        ContinuationHeader old = target.continuationHeaders.put(
                lowerKey, new ContinuationHeader(headerName, utf8));
        if (old != null) {
            old.wipeValue();
        }
    }

    // -------------------------------------------------------------------------
    // Pure Header / Token / Number / ASCII Parsing Helpers
    // -------------------------------------------------------------------------

    static byte[] extractUtf8OrBytes(Object value) {
        if (value instanceof String s && !s.isEmpty()) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            if (utf8.length <= AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return utf8;
            }
            BridgeCodecSupport.wipe(utf8);
        } else if (value instanceof byte[] b && b.length > 0
                && b.length <= AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            return b.clone();
        }
        return null;
    }

    static byte[] decodeBase64Bounded(String raw, int maxDecodedBytes) {
        String trimmed = trimAsciiWhitespace(raw, 0, raw.length());
        if (trimmed.isEmpty() || trimmed.length() > ((maxDecodedBytes + 2) / 3) * 4 + 8) {
            return null;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(trimmed);
            if (decoded.length > maxDecodedBytes) {
                BridgeCodecSupport.wipe(decoded);
                return null;
            }
            return decoded;
        } catch (IllegalArgumentException bad) {
            return null;
        }
    }

    static int indexOfByte(byte[] data, byte target, int from, int end) {
        for (int i = from; i < end; i++) {
            if (data[i] == target) {
                return i;
            }
        }
        return -1;
    }

    static Long parseOptionalAsciiLong(byte[] data, int start, int end) {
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

    static Long extractExactLong(Object raw) {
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

    static Integer extractExactInt(Object raw) {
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
    static Long parseFlexibleIntegralLong(Object raw) {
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

    static String trimAsciiWhitespace(String text, int start, int end) {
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

    static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    static boolean isPrintableAsciiHeaderBytes(byte[] bytes) {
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

    static boolean isPrintableAsciiHeaderString(String text) {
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

    static boolean isValidHttpHeaderName(String name) {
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

    static String decodeStrictHeaderAscii(byte[] bytes, String label)
            throws AppleGsaAuthSession.AuthException {
        if (bytes == null || bytes.length == 0 || !isPrintableAsciiHeaderBytes(bytes)) {
            throw new AppleGsaAuthSession.AuthException(
                    AppleGsaAuthSession.AuthErrorCode.PROTOCOL_ERROR, null, null, null,
                    "Invalid HTTP header bytes for " + label);
        }
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    static byte[] encodeBoundedAsciiHeaderUtf8(String value) {
        if (value == null || value.isEmpty() || value.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            return null;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                || !isPrintableAsciiHeaderString(value)
                || !isPrintableAsciiHeaderBytes(utf8)) {
            BridgeCodecSupport.wipe(utf8);
            return null;
        }
        return utf8;
    }

    static byte[] encodeBoundedResponseHeaderUtf8(String value) {
        if (value == null || value.isEmpty() || value.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES
                || BridgeCodecSupport.hasControlChar(value)) {
            return null;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
            BridgeCodecSupport.wipe(utf8);
            return null;
        }
        return utf8;
    }

    static String sanitizeHeaderText(String text, int maxLen) {
        if (text == null || text.isEmpty() || text.length() > maxLen
                || !isPrintableAsciiHeaderString(text)) {
            throw new IllegalArgumentException("Invalid GSA header configuration text");
        }
        return text;
    }

    static String sanitizeAuthType(String raw) {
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

    static String sanitizeDisplayText(String raw, int maxLen) {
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

    static String sanitizeTokenLabel(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "sms";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > maxLen || BridgeCodecSupport.hasControlChar(trimmed)) {
            return "sms";
        }
        return trimmed;
    }
}
