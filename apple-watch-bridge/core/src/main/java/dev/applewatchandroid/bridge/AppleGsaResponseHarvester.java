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
    static final int MAX_STOREFRONT_BYTES = 64;
    private static final int MAX_HEADER_NAME_LEN = 128;
    private static final byte[] COM_APPLE_PREFIX = "com.apple.".getBytes(StandardCharsets.US_ASCII);
    private static final String[] DSID_PLIST_KEYS = new String[]{
            "dsid", "DsPrsId", "dsPrsId", "DSID", "personID"
    };
    private static final String[] DSID_HEADERS = new String[]{
            "X-Apple-DSID", "X-Apple-I-DSID", "X-Apple-DsPrsId", "X-Dsid"
    };
    private static final String[] STOREFRONT_PLIST_KEYS = new String[]{
            "storefront", "storeFront", "storefrontID", "storeFrontID"
    };
    private static final String[] STOREFRONT_HEADERS = new String[]{
            "X-Apple-Store-Front", "X-Apple-I-Store-Front", "X-Apple-Storefront"
    };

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
        boolean masterTokenUpgraded;
        byte[] petTokenUtf8;
        byte[] hbTokenUtf8;
        byte[] shortLivedTokenUtf8;
        byte[] continuationKeyUtf8;
        byte[] passwordResetKeyUtf8;
        byte[] idmsDataUtf8;
        byte[] storefrontUtf8;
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
            BridgeCodecSupport.wipe(storefrontUtf8);
            storefrontUtf8 = null;
            sessionCookieIsString = null;
            masterTokenUpgraded = false;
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

            byte[] dsidBytes = extractFirstValidatedDsid(spd, DSID_PLIST_KEYS);
            if (dsidBytes != null) {
                replaceBytesField(target.dsidUtf8, dsidBytes, v -> target.dsidUtf8 = v);
            }

            byte[] storefrontBytes = extractFirstValidatedStorefront(spd, STOREFRONT_PLIST_KEYS);
            if (storefrontBytes != null) {
                replaceBytesField(target.storefrontUtf8, storefrontBytes, v -> target.storefrontUtf8 = v);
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

            if (target.petTokenUtf8 == null) {
                byte[] directPet = extractDirectPet(spd);
                if (directPet != null) {
                    replaceBytesField(target.petTokenUtf8, directPet, v -> target.petTokenUtf8 = v);
                }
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

    static void harvestAppTokenExtras(
            Map<?, ?> etMap,
            AppleGsaHttpClient.HttpResponse resp,
            HarvestedData out) throws AppleGsaAuthSession.AuthException {
        if (resp != null) {
            harvestResponseHeadersInto(resp, out);
        }
        if (etMap != null) {
            byte[] dsidBytes = extractFirstValidatedDsid(etMap, DSID_PLIST_KEYS);
            if (dsidBytes != null) {
                replaceBytesField(out.dsidUtf8, dsidBytes, v -> out.dsidUtf8 = v);
            }
            byte[] directPet = extractDirectPet(etMap);
            if (directPet != null) {
                replaceBytesField(out.petTokenUtf8, directPet, v -> out.petTokenUtf8 = v);
            }
            byte[] storefrontBytes = extractFirstValidatedStorefront(etMap, STOREFRONT_PLIST_KEYS);
            if (storefrontBytes != null) {
                replaceBytesField(out.storefrontUtf8, storefrontBytes, v -> out.storefrontUtf8 = v);
            }
        }
    }

    /**
     * Harvests validated metadata and token fields from a 2xx secondary-authentication body
     * ({@code /validate} XML plist {@code Response} or SMS verification JSON body), mirroring
     * iOS 26.2 {@code akd} {@code updateWithSecondaryAuthenticationBody:} /
     * {@code _harvestCommonFieldsFromBody:}.
     *
     * <p>Invalid or empty scalar fields are ignored without polluting session state; token maps
     * enforce the existing vault cap ({@link AppleAccountVaultCodec#MAX_SERVICE_TOKENS}).</p>
     */
    static void harvestSecondaryAuthBodyInto(Map<?, ?> bodyMap, HarvestedData target)
            throws AppleGsaAuthSession.AuthException {
        if (bodyMap == null || target == null) {
            return;
        }
        byte[] dsidBytes = extractFirstValidatedDsid(bodyMap, DSID_PLIST_KEYS);
        if (dsidBytes != null) {
            replaceBytesField(target.dsidUtf8, dsidBytes, v -> target.dsidUtf8 = v);
        }
        byte[] altDsidBytes = extractValidatedBoundedUtf8(bodyMap.get("adsid"));
        if (altDsidBytes != null) {
            replaceBytesField(target.altDsidUtf8, altDsidBytes, v -> target.altDsidUtf8 = v);
        }
        byte[] appleIdBytes = extractValidatedBoundedUtf8(bodyMap.get("acname"));
        if (appleIdBytes != null) {
            replaceBytesField(target.appleIdUtf8, appleIdBytes, v -> target.appleIdUtf8 = v);
        }
        byte[] idmsDataBytes = extractValidatedAsciiHeaderBytes(bodyMap.get("idmsdata"));
        if (idmsDataBytes != null) {
            replaceBytesField(target.idmsDataUtf8, idmsDataBytes, v -> target.idmsDataUtf8 = v);
        }
        byte[] directPet = extractDirectPet(bodyMap);
        if (directPet != null) {
            replaceBytesField(target.petTokenUtf8, directPet, v -> target.petTokenUtf8 = v);
        }
        byte[] storefrontBytes = extractFirstValidatedStorefront(bodyMap, STOREFRONT_PLIST_KEYS);
        if (storefrontBytes != null) {
            replaceBytesField(target.storefrontUtf8, storefrontBytes, v -> target.storefrontUtf8 = v);
        }
        Object rawTokens = bodyMap.get("t");
        if (rawTokens instanceof Map<?, ?> tokensMap) {
            mergePlistTokenMapInto(tokensMap, target);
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

        byte[] nextMasterToken = null;
        byte[] nextSk = null;
        byte[] nextEncSk = null;
        byte[] nextCookieC = null;
        try {
            String identityTokenHdr = resp.firstHeader("X-Apple-Identity-Token");
            if (identityTokenHdr != null && !identityTokenHdr.isEmpty()) {
                ParsedColonToken parsed = decodeColonToken(identityTokenHdr);
                if (parsed != null) {
                    if (parsed.valueUtf8 != null && parsed.valueUtf8.length > 0) {
                        nextMasterToken = parsed.valueUtf8;
                    } else {
                        BridgeCodecSupport.wipe(parsed.valueUtf8);
                    }
                }
            }

            String sessionKeyHdr = resp.firstHeader("X-Apple-Session-Key");
            if (sessionKeyHdr != null && !sessionKeyHdr.isEmpty()) {
                byte[] sk = decodeBase64Bounded(sessionKeyHdr, 64);
                if (sk != null) {
                    if (sk.length == AppleGsaSrpClient.SESSION_KEY_LEN) {
                        nextSk = sk;
                    } else {
                        BridgeCodecSupport.wipe(sk);
                    }
                }
            }

            String encSessionKeyHdr = resp.firstHeader("X-Apple-Encrypted-Session-Key");
            if (encSessionKeyHdr != null && !encSessionKeyHdr.isEmpty()) {
                byte[] encSk = decodeBase64Bounded(encSessionKeyHdr, AppleAccountVaultCodec.MAX_FIELD_BYTES);
                if (encSk != null) {
                    if (encSk.length > 0) {
                        nextEncSk = encSk;
                    } else {
                        BridgeCodecSupport.wipe(encSk);
                    }
                }
            }

            // Mirror iOS 26.2 -[AKMasterToken updateWithHTTPURLResponse:]: require all 3 headers
            // atomically and store decoded X-Apple-Encrypted-Session-Key into cookie "c" as binary data.
            if (nextMasterToken != null && nextSk != null && nextEncSk != null) {
                nextCookieC = nextEncSk.clone();
                replaceBytesField(target.gsIdmsTokenUtf8, nextMasterToken, v -> target.gsIdmsTokenUtf8 = v);
                nextMasterToken = null;
                replaceBytesField(target.sessionKeySk, nextSk, v -> target.sessionKeySk = v);
                nextSk = null;
                replaceBytesField(target.encryptedSessionKey, nextEncSk, v -> target.encryptedSessionKey = v);
                nextEncSk = null;
                replaceBytesField(target.sessionCookieC, nextCookieC, v -> target.sessionCookieC = v);
                nextCookieC = null;
                target.sessionCookieIsString = Boolean.FALSE;
                target.masterTokenUpgraded = true;
            }
        } finally {
            BridgeCodecSupport.wipe(nextMasterToken);
            BridgeCodecSupport.wipe(nextSk);
            BridgeCodecSupport.wipe(nextEncSk);
            BridgeCodecSupport.wipe(nextCookieC);
        }

        String petHdr = resp.firstHeader("X-Apple-PE-Token");
        if (petHdr != null && !petHdr.isEmpty()) {
            byte[] pet = decodeSingleTokenHeader(petHdr);
            if (pet != null) {
                replaceBytesField(target.petTokenUtf8, pet, v -> target.petTokenUtf8 = v);
            }
        }

        String hbHdr = resp.firstHeader("X-Apple-HB-Token");
        if (hbHdr != null && !hbHdr.isEmpty()) {
            byte[] hb = decodeSingleTokenHeader(hbHdr);
            if (hb != null) {
                replaceBytesField(target.hbTokenUtf8, hb, v -> target.hbTokenUtf8 = v);
            }
        }

        String slHdr = resp.firstHeader("X-Apple-SL-Token");
        if (slHdr != null && !slHdr.isEmpty()) {
            byte[] sl = decodeSingleTokenHeader(slHdr);
            if (sl != null) {
                replaceBytesField(target.shortLivedTokenUtf8, sl, v -> target.shortLivedTokenUtf8 = v);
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

        byte[] dsidBytes = null;
        for (int i = 0; i < DSID_HEADERS.length; i++) {
            dsidBytes = extractValidatedDsid(resp.firstHeader(DSID_HEADERS[i]));
            if (dsidBytes != null) {
                break;
            }
        }
        if (dsidBytes != null) {
            replaceBytesField(target.dsidUtf8, dsidBytes, v -> target.dsidUtf8 = v);
        }

        byte[] storefrontBytes = null;
        for (int i = 0; i < STOREFRONT_HEADERS.length; i++) {
            storefrontBytes = extractValidatedStorefront(resp.firstHeader(STOREFRONT_HEADERS[i]));
            if (storefrontBytes != null) {
                break;
            }
        }
        if (storefrontBytes != null) {
            replaceBytesField(target.storefrontUtf8, storefrontBytes, v -> target.storefrontUtf8 = v);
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
     * Zero-String decoder for single-token headers ({@code X-Apple-PE-Token},
     * {@code X-Apple-HB-Token}, {@code X-Apple-SL-Token}) supporting raw {@code value},
     * {@code value:duration[:cts]}, {@code com.apple.*:value[:lifetime]}, and
     * {@code altDsid:value[:lifetime]} without allocating secret {@link String}s.
     */
    static byte[] decodeSingleTokenHeader(String base64Value) {
        if (base64Value == null || base64Value.isEmpty()) {
            return null;
        }
        byte[] decoded = decodeBase64Bounded(base64Value, AppleAccountVaultCodec.MAX_FIELD_BYTES * 2);
        if (decoded == null || decoded.length == 0) {
            BridgeCodecSupport.wipe(decoded);
            return null;
        }
        try {
            int start = 0;
            int end = decoded.length;
            while (start < end && isAsciiWhitespace((char) (decoded[start] & 0xFF))) {
                start++;
            }
            while (end > start && isAsciiWhitespace((char) (decoded[end - 1] & 0xFF))) {
                end--;
            }
            if (start >= end) {
                return null;
            }
            int colon0 = indexOfByte(decoded, (byte) ':', start, end);
            int valStart;
            int valEnd;
            if (colon0 < 0) {
                valStart = start;
                valEnd = end;
            } else {
                int colon1 = indexOfByte(decoded, (byte) ':', colon0 + 1, end);
                int seg1Start = colon0 + 1;
                int seg1End = colon1 < 0 ? end : colon1;
                if (startsWithAsciiPrefix(decoded, start, colon0, COM_APPLE_PREFIX)) {
                    valStart = seg1Start;
                    valEnd = seg1End;
                } else if (isNonEmptyAsciiDigits(decoded, seg1Start, seg1End)) {
                    valStart = start;
                    valEnd = colon0;
                } else {
                    valStart = seg1Start;
                    valEnd = seg1End;
                }
            }
            int len = valEnd - valStart;
            if (len <= 0 || len > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return null;
            }
            return Arrays.copyOfRange(decoded, valStart, valEnd);
        } finally {
            BridgeCodecSupport.wipe(decoded);
        }
    }

    static byte[] validateDecimalDsid(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }
        int start = 0;
        int end = raw.length;
        while (start < end && isAsciiWhitespace((char) (raw[start] & 0xFF))) {
            start++;
        }
        while (end > start && isAsciiWhitespace((char) (raw[end - 1] & 0xFF))) {
            end--;
        }
        int len = end - start;
        if (len <= 0 || len > 20 || !isNonEmptyAsciiDigits(raw, start, end)) {
            return null;
        }
        byte[] trimmed = Arrays.copyOfRange(raw, start, end);
        try {
            long parsed = WatchAccountSyncCodec.parseDecimalLong(trimmed);
            if (parsed <= 0L) {
                BridgeCodecSupport.wipe(trimmed);
                return null;
            }
            return trimmed;
        } catch (IllegalArgumentException bad) {
            BridgeCodecSupport.wipe(trimmed);
            return null;
        }
    }

    static byte[] extractValidatedDsid(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof byte[] bytes) {
            return validateDecimalDsid(bytes);
        }
        if (raw instanceof String s) {
            if (s.isEmpty() || s.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return null;
            }
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            try {
                return validateDecimalDsid(utf8);
            } finally {
                BridgeCodecSupport.wipe(utf8);
            }
        }
        Long exact = extractExactLong(raw);
        if (exact != null && exact.longValue() > 0L) {
            return Long.toString(exact.longValue()).getBytes(StandardCharsets.US_ASCII);
        }
        return null;
    }

    static byte[] validateStorefront(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }
        int start = 0;
        int end = raw.length;
        while (start < end && isAsciiWhitespace((char) (raw[start] & 0xFF))) {
            start++;
        }
        while (end > start && isAsciiWhitespace((char) (raw[end - 1] & 0xFF))) {
            end--;
        }
        int len = end - start;
        if (len <= 0 || len > MAX_STOREFRONT_BYTES) {
            return null;
        }
        for (int i = start; i < end; i++) {
            int b = raw[i] & 0xFF;
            if (b < 0x20 || b > 0x7E) {
                return null;
            }
        }
        return Arrays.copyOfRange(raw, start, end);
    }

    static byte[] extractValidatedStorefront(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof byte[] bytes) {
            return validateStorefront(bytes);
        }
        if (raw instanceof String s) {
            if (s.isEmpty() || s.length() > AppleAccountVaultCodec.MAX_FIELD_BYTES) {
                return null;
            }
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            try {
                return validateStorefront(utf8);
            } finally {
                BridgeCodecSupport.wipe(utf8);
            }
        }
        Long exact = extractExactLong(raw);
        if (exact != null && exact.longValue() > 0L) {
            return Long.toString(exact.longValue()).getBytes(StandardCharsets.US_ASCII);
        }
        return null;
    }

    private static byte[] extractFirstValidatedDsid(Map<?, ?> map, String[] keys) {
        for (int i = 0; i < keys.length; i++) {
            byte[] val = extractValidatedDsid(map.get(keys[i]));
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    private static byte[] extractFirstValidatedStorefront(Map<?, ?> map, String[] keys) {
        for (int i = 0; i < keys.length; i++) {
            byte[] val = extractValidatedStorefront(map.get(keys[i]));
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    private static byte[] extractDirectPet(Map<?, ?> map) {
        byte[] upper = extractUtf8OrBytes(map.get("PET"));
        if (upper != null) {
            return upper;
        }
        return extractUtf8OrBytes(map.get("pet"));
    }

    private static boolean startsWithAsciiPrefix(byte[] data, int start, int end, byte[] prefix) {
        if (end - start < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[start + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNonEmptyAsciiDigits(byte[] data, int start, int end) {
        if (start >= end) {
            return false;
        }
        for (int i = start; i < end; i++) {
            int b = data[i] & 0xFF;
            if (b < '0' || b > '9') {
                return false;
            }
        }
        return true;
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

    static byte[] extractValidatedBoundedUtf8(Object value) {
        if (value instanceof String s) {
            return encodeBoundedResponseHeaderUtf8(s);
        }
        if (value instanceof byte[] b) {
            if (b.length == 0
                    || b.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                    || !AppleBinaryPropertyList.isValidUtf8(b, 0, b.length)
                    || hasUtf8ControlBytes(b)) {
                return null;
            }
            return b.clone();
        }
        return null;
    }

    static byte[] extractValidatedAsciiHeaderBytes(Object value) {
        if (value instanceof String s) {
            return encodeBoundedAsciiHeaderUtf8(s);
        }
        if (value instanceof byte[] b) {
            if (b.length == 0
                    || b.length > AppleAccountVaultCodec.MAX_FIELD_BYTES
                    || !isPrintableAsciiHeaderBytes(b)) {
                return null;
            }
            return b.clone();
        }
        return null;
    }

    private static boolean hasUtf8ControlBytes(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            if (v < 0x20 || v == 0x7F) {
                return true;
            }
            if (v == 0xC2 && i + 1 < bytes.length) {
                int next = bytes[i + 1] & 0xFF;
                if (next >= 0x80 && next <= 0x9F) {
                    return true;
                }
            }
        }
        return false;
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
