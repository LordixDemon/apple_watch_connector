package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Portable AES-256-GCM authenticated vault codec for Apple Account GSA/HSA2 session tokens.
 *
 * <p>Wire container format (modeled on {@link PairingSessionEnvelope}):
 * {@code MAGIC ('A','W','A','V',1) || ivLen (12) || iv (12B) || ciphertext + 16B GCM tag}, with
 * {@code AAD = MAGIC || scopeAscii}. Inner plaintext is a bounded binary plist where every
 * sensitive token and account identifier is stored as {@code byte[]} so
 * {@link BoundedXmlPlistParser#wipeDecodedGraph(Object)} wipes the entire decoded graph in
 * {@code finally}. Never persists user passwords. Strictly Android API 33 compatible.</p>
 */
final class AppleAccountVaultCodec {
    static final byte[] MAGIC = new byte[]{'A', 'W', 'A', 'V', 1};
    static final int SCHEMA_VERSION = 1;
    static final int IV_LENGTH = 12;
    static final int TAG_LENGTH_BITS = 128;
    static final int TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8;

    static final int MAX_PLAINTEXT_BYTES = 128 * 1024;
    static final int MIN_CONTAINER_BYTES =
            MAGIC.length + 1 + IV_LENGTH + TAG_LENGTH_BYTES + 1; // 35 bytes (non-empty plaintext)
    static final int MAX_CONTAINER_BYTES =
            MAX_PLAINTEXT_BYTES + MAGIC.length + 1 + IV_LENGTH + TAG_LENGTH_BYTES; // 131,106 bytes
    static final int MAX_SERVICE_TOKENS = 64;
    static final int MAX_FIELD_BYTES = 8192;
    static final int MAX_PLIST_OBJECTS = 1024;
    static final int MAX_SCOPE_LEN = 256;
    static final int MAX_TOKEN_NAME_LEN = 128;
    static final int MAX_ENUM_TEXT_LEN = 64;

    static final String DEFAULT_SCOPE = "AppleWatchBridge/AppleAccountVault/v1";
    static final String TOKEN_PET = "com.apple.gs.idms.pet";
    static final String TOKEN_PLT = "com.apple.gs.idms.plt";
    static final String TOKEN_IDMSDATA = "com.apple.gs.idmsdata";
    static final String TOKEN_PASSBOOK_AUTH = "com.apple.gs.pb.auth";

    private AppleAccountVaultCodec() {
    }

    static final class TokenEntry implements AutoCloseable {
        private final byte[] valueUtf8;
        private final Long lifetimeSeconds;
        private final Long creationTimeMs;
        private boolean destroyed;

        TokenEntry(byte[] valueUtf8, Long lifetimeSeconds, Long creationTimeMs) {
            if (valueUtf8 == null || valueUtf8.length == 0 || valueUtf8.length > MAX_FIELD_BYTES) {
                throw new IllegalArgumentException("Invalid vault token value length");
            }
            this.valueUtf8 = valueUtf8.clone();
            this.lifetimeSeconds = lifetimeSeconds;
            this.creationTimeMs = creationTimeMs;
        }

        byte[] valueUtf8() {
            return destroyed ? null : valueUtf8.clone();
        }

        Long lifetimeSeconds() {
            return destroyed ? null : lifetimeSeconds;
        }

        Long creationTimeMs() {
            return destroyed ? null : creationTimeMs;
        }

        boolean isDestroyed() {
            return destroyed;
        }

        TokenEntry copy() {
            if (destroyed) {
                throw new IllegalStateException("TokenEntry is destroyed");
            }
            return new TokenEntry(valueUtf8, lifetimeSeconds, creationTimeMs);
        }

        void destroy() {
            destroyed = true;
            Arrays.fill(valueUtf8, (byte) 0);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "TokenEntry[value withheld]";
        }
    }

    /**
     * Non-PII, non-secret status summary suitable for UI display, IPC, and diagnostic logging.
     * Contains zero emails, DSIDs, altDSIDs, device UUIDs, or token values.
     */
    record SanitizedStatus(
            boolean signedIn,
            String authType,
            String anisetteMode,
            long updatedAtEpochMs,
            boolean hasPet,
            boolean hasPlt,
            boolean hasIdmsData,
            boolean hasPassbookAuth,
            List<String> serviceTokenNames) {

        SanitizedStatus {
            serviceTokenNames = serviceTokenNames == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(serviceTokenNames));
        }

        static SanitizedStatus signedOut() {
            return new SanitizedStatus(false, null, null, 0L, false, false, false, false, List.of());
        }
    }

    static final class VaultRecord implements AutoCloseable {
        private final int schemaVersion;
        private final long updatedAtEpochMs;
        private final String anisetteMode;
        private final String authType;
        private final boolean sessionCookieIsString;

        private final byte[] appleIdUtf8;
        private final byte[] altDsidUtf8;
        private final byte[] dsidUtf8;
        private final byte[] gsIdmsTokenUtf8;
        private final byte[] sessionKeySk;
        private final byte[] encryptedSessionKey;
        private final byte[] sessionCookieC;
        private final byte[] petTokenUtf8;
        private final byte[] hbTokenUtf8;
        private final byte[] shortLivedTokenUtf8;
        private final byte[] continuationKeyUtf8;
        private final byte[] passwordResetKeyUtf8;
        private final byte[] idmsDataUtf8;
        private final byte[] localDeviceUuidUtf8;
        private final byte[] companionAnisetteUrlUtf8;
        private final byte[] storefrontUtf8;
        private final Map<String, TokenEntry> serviceTokens;
        private boolean destroyed;

        VaultRecord(
                int schemaVersion,
                long updatedAtEpochMs,
                String anisetteMode,
                String authType,
                boolean sessionCookieIsString,
                byte[] appleIdUtf8,
                byte[] altDsidUtf8,
                byte[] dsidUtf8,
                byte[] gsIdmsTokenUtf8,
                byte[] sessionKeySk,
                byte[] encryptedSessionKey,
                byte[] sessionCookieC,
                byte[] petTokenUtf8,
                byte[] hbTokenUtf8,
                byte[] shortLivedTokenUtf8,
                byte[] continuationKeyUtf8,
                byte[] passwordResetKeyUtf8,
                byte[] idmsDataUtf8,
                byte[] localDeviceUuidUtf8,
                byte[] companionAnisetteUrlUtf8,
                Map<String, TokenEntry> serviceTokens) {
            this(
                    schemaVersion,
                    updatedAtEpochMs,
                    anisetteMode,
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
                    companionAnisetteUrlUtf8,
                    serviceTokens,
                    null);
        }

        VaultRecord(
                int schemaVersion,
                long updatedAtEpochMs,
                String anisetteMode,
                String authType,
                boolean sessionCookieIsString,
                byte[] appleIdUtf8,
                byte[] altDsidUtf8,
                byte[] dsidUtf8,
                byte[] gsIdmsTokenUtf8,
                byte[] sessionKeySk,
                byte[] encryptedSessionKey,
                byte[] sessionCookieC,
                byte[] petTokenUtf8,
                byte[] hbTokenUtf8,
                byte[] shortLivedTokenUtf8,
                byte[] continuationKeyUtf8,
                byte[] passwordResetKeyUtf8,
                byte[] idmsDataUtf8,
                byte[] localDeviceUuidUtf8,
                byte[] companionAnisetteUrlUtf8,
                Map<String, TokenEntry> serviceTokens,
                byte[] storefrontUtf8) {
            if (schemaVersion != SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported Apple account vault schema version");
            }
            if (updatedAtEpochMs < 0L || updatedAtEpochMs > BridgeCodecSupport.MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid vault timestamp");
            }
            validateOptionalEnumText(anisetteMode, "anisetteMode");
            validateOptionalEnumText(authType, "authType");
            if (sessionKeySk != null && sessionKeySk.length != AppleGsaSrpClient.SESSION_KEY_LEN) {
                throw new IllegalArgumentException("Invalid vault session key length");
            }

            byte[] cAppleId = null;
            byte[] cAltDsid = null;
            byte[] cDsid = null;
            byte[] cGsIdmsToken = null;
            byte[] cSessionKeySk = null;
            byte[] cEncryptedSessionKey = null;
            byte[] cSessionCookieC = null;
            byte[] cPetToken = null;
            byte[] cHbToken = null;
            byte[] cShortLivedToken = null;
            byte[] cContinuationKey = null;
            byte[] cPasswordResetKey = null;
            byte[] cIdmsData = null;
            byte[] cLocalDeviceUuid = null;
            byte[] cCompanionAnisetteUrl = null;
            byte[] cStorefront = null;
            LinkedHashMap<String, TokenEntry> tokenCopies = new LinkedHashMap<>();
            boolean ok = false;
            try {
                cAppleId = cloneBoundedField(appleIdUtf8);
                cAltDsid = cloneBoundedField(altDsidUtf8);
                cDsid = cloneBoundedField(dsidUtf8);
                cGsIdmsToken = cloneBoundedField(gsIdmsTokenUtf8);
                cSessionKeySk = cloneBoundedField(sessionKeySk);
                cEncryptedSessionKey = cloneBoundedField(encryptedSessionKey);
                cSessionCookieC = cloneBoundedField(sessionCookieC);
                cPetToken = cloneBoundedField(petTokenUtf8);
                cHbToken = cloneBoundedField(hbTokenUtf8);
                cShortLivedToken = cloneBoundedField(shortLivedTokenUtf8);
                cContinuationKey = cloneBoundedField(continuationKeyUtf8);
                cPasswordResetKey = cloneBoundedField(passwordResetKeyUtf8);
                cIdmsData = cloneBoundedField(idmsDataUtf8);
                cLocalDeviceUuid = cloneBoundedField(localDeviceUuidUtf8);
                cCompanionAnisetteUrl = cloneBoundedField(companionAnisetteUrlUtf8);
                cStorefront = cloneBoundedField(storefrontUtf8);

                if (serviceTokens != null) {
                    if (serviceTokens.size() > MAX_SERVICE_TOKENS) {
                        throw new IllegalArgumentException("Too many service tokens in vault");
                    }
                    for (Map.Entry<String, TokenEntry> entry : serviceTokens.entrySet()) {
                        String name = entry.getKey();
                        TokenEntry val = entry.getValue();
                        validateTokenName(name);
                        if (val == null || val.isDestroyed()) {
                            throw new IllegalArgumentException("Null or destroyed service token entry");
                        }
                        tokenCopies.put(name, val.copy());
                    }
                }
                ok = true;
            } finally {
                if (!ok) {
                    wipe(cAppleId);
                    wipe(cAltDsid);
                    wipe(cDsid);
                    wipe(cGsIdmsToken);
                    wipe(cSessionKeySk);
                    wipe(cEncryptedSessionKey);
                    wipe(cSessionCookieC);
                    wipe(cPetToken);
                    wipe(cHbToken);
                    wipe(cShortLivedToken);
                    wipe(cContinuationKey);
                    wipe(cPasswordResetKey);
                    wipe(cIdmsData);
                    wipe(cLocalDeviceUuid);
                    wipe(cCompanionAnisetteUrl);
                    wipe(cStorefront);
                    destroyTokenMap(tokenCopies);
                }
            }

            this.schemaVersion = schemaVersion;
            this.updatedAtEpochMs = updatedAtEpochMs;
            this.anisetteMode = anisetteMode;
            this.authType = authType;
            this.sessionCookieIsString = sessionCookieIsString;
            this.appleIdUtf8 = cAppleId;
            this.altDsidUtf8 = cAltDsid;
            this.dsidUtf8 = cDsid;
            this.gsIdmsTokenUtf8 = cGsIdmsToken;
            this.sessionKeySk = cSessionKeySk;
            this.encryptedSessionKey = cEncryptedSessionKey;
            this.sessionCookieC = cSessionCookieC;
            this.petTokenUtf8 = cPetToken;
            this.hbTokenUtf8 = cHbToken;
            this.shortLivedTokenUtf8 = cShortLivedToken;
            this.continuationKeyUtf8 = cContinuationKey;
            this.passwordResetKeyUtf8 = cPasswordResetKey;
            this.idmsDataUtf8 = cIdmsData;
            this.localDeviceUuidUtf8 = cLocalDeviceUuid;
            this.companionAnisetteUrlUtf8 = cCompanionAnisetteUrl;
            this.storefrontUtf8 = cStorefront;
            this.serviceTokens = Collections.unmodifiableMap(tokenCopies);
        }

        int schemaVersion() { return schemaVersion; }
        long updatedAtEpochMs() { return destroyed ? 0L : updatedAtEpochMs; }
        String anisetteMode() { return destroyed ? null : anisetteMode; }
        String authType() { return destroyed ? null : authType; }
        boolean sessionCookieIsString() { return !destroyed && sessionCookieIsString; }

        byte[] appleIdUtf8() { return copyIfAlive(appleIdUtf8); }
        byte[] altDsidUtf8() { return copyIfAlive(altDsidUtf8); }
        byte[] dsidUtf8() { return copyIfAlive(dsidUtf8); }
        byte[] gsIdmsTokenUtf8() { return copyIfAlive(gsIdmsTokenUtf8); }
        byte[] sessionKeySk() { return copyIfAlive(sessionKeySk); }
        byte[] encryptedSessionKey() { return copyIfAlive(encryptedSessionKey); }
        byte[] sessionCookieC() { return copyIfAlive(sessionCookieC); }
        byte[] petTokenUtf8() { return copyIfAlive(petTokenUtf8); }
        byte[] hbTokenUtf8() { return copyIfAlive(hbTokenUtf8); }
        byte[] shortLivedTokenUtf8() { return copyIfAlive(shortLivedTokenUtf8); }
        byte[] continuationKeyUtf8() { return copyIfAlive(continuationKeyUtf8); }
        byte[] passwordResetKeyUtf8() { return copyIfAlive(passwordResetKeyUtf8); }
        byte[] idmsDataUtf8() { return copyIfAlive(idmsDataUtf8); }
        byte[] localDeviceUuidUtf8() { return copyIfAlive(localDeviceUuidUtf8); }
        byte[] companionAnisetteUrlUtf8() { return copyIfAlive(companionAnisetteUrlUtf8); }
        byte[] storefrontUtf8() { return copyIfAlive(storefrontUtf8); }

        Map<String, TokenEntry> copyServiceTokens() {
            if (destroyed) {
                return Map.of();
            }
            LinkedHashMap<String, TokenEntry> copy = new LinkedHashMap<>();
            boolean ok = false;
            try {
                for (Map.Entry<String, TokenEntry> entry : serviceTokens.entrySet()) {
                    copy.put(entry.getKey(), entry.getValue().copy());
                }
                ok = true;
                return Collections.unmodifiableMap(copy);
            } finally {
                if (!ok) {
                    destroyTokenMap(copy);
                }
            }
        }

        TokenEntry copyServiceToken(String name) {
            if (destroyed || name == null) {
                return null;
            }
            TokenEntry entry = serviceTokens.get(name);
            return entry == null ? null : entry.copy();
        }

        boolean isDestroyed() {
            return destroyed;
        }

        boolean hasCompanionAnisetteUrl() {
            return !destroyed
                    && companionAnisetteUrlUtf8 != null
                    && companionAnisetteUrlUtf8.length > 0;
        }

        SanitizedStatus sanitizedStatus() {
            if (destroyed) {
                return SanitizedStatus.signedOut();
            }
            boolean signedIn = altDsidUtf8 != null && altDsidUtf8.length > 0
                    && gsIdmsTokenUtf8 != null && gsIdmsTokenUtf8.length > 0;
            TreeSet<String> sortedNames = new TreeSet<>(serviceTokens.keySet());
            return new SanitizedStatus(
                    signedIn,
                    authType,
                    anisetteMode,
                    updatedAtEpochMs,
                    (petTokenUtf8 != null && petTokenUtf8.length > 0)
                            || serviceTokens.containsKey(TOKEN_PET),
                    serviceTokens.containsKey(TOKEN_PLT),
                    (idmsDataUtf8 != null && idmsDataUtf8.length > 0)
                            || serviceTokens.containsKey(TOKEN_IDMSDATA),
                    serviceTokens.containsKey(TOKEN_PASSBOOK_AUTH),
                    new ArrayList<>(sortedNames));
        }

        VaultRecord copy() {
            if (destroyed) {
                throw new IllegalStateException("VaultRecord is destroyed");
            }
            return new VaultRecord(
                    schemaVersion,
                    updatedAtEpochMs,
                    anisetteMode,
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
                    companionAnisetteUrlUtf8,
                    serviceTokens,
                    storefrontUtf8);
        }

        void destroy() {
            destroyed = true;
            destroyOwnByteArrays();
            destroyTokenMap(serviceTokens);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "VaultRecord[schema=" + schemaVersion
                    + ", serviceTokens=" + serviceTokens.size()
                    + ", secrets withheld]";
        }

        private byte[] copyIfAlive(byte[] field) {
            return destroyed || field == null ? null : field.clone();
        }

        private void destroyOwnByteArrays() {
            wipe(appleIdUtf8);
            wipe(altDsidUtf8);
            wipe(dsidUtf8);
            wipe(gsIdmsTokenUtf8);
            wipe(sessionKeySk);
            wipe(encryptedSessionKey);
            wipe(sessionCookieC);
            wipe(petTokenUtf8);
            wipe(hbTokenUtf8);
            wipe(shortLivedTokenUtf8);
            wipe(continuationKeyUtf8);
            wipe(passwordResetKeyUtf8);
            wipe(idmsDataUtf8);
            wipe(localDeviceUuidUtf8);
            wipe(companionAnisetteUrlUtf8);
            wipe(storefrontUtf8);
        }
    }

    // -------------------------------------------------------------------------
    // Plaintext Binary Plist Codec (for DesktopSecretStore & AES-GCM sealing)
    // -------------------------------------------------------------------------

    static byte[] encodePlaintext(VaultRecord record) throws IOException {
        if (record == null || record.isDestroyed()) {
            throw new IllegalArgumentException("VaultRecord is absent or destroyed");
        }
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        try {
            root.put("schemaVersion", Long.valueOf(record.schemaVersion()));
            root.put("updatedAtEpochMs", Long.valueOf(record.updatedAtEpochMs()));
            if (record.anisetteMode() != null) {
                root.put("anisetteMode", record.anisetteMode());
            }
            if (record.authType() != null) {
                root.put("authType", record.authType());
            }
            root.put("sessionCookieIsString", Boolean.valueOf(record.sessionCookieIsString()));

            putIfPresent(root, "appleIdUtf8", record.appleIdUtf8());
            putIfPresent(root, "altDsidUtf8", record.altDsidUtf8());
            putIfPresent(root, "dsidUtf8", record.dsidUtf8());
            putIfPresent(root, "gsIdmsTokenUtf8", record.gsIdmsTokenUtf8());
            putIfPresent(root, "sessionKeySk", record.sessionKeySk());
            putIfPresent(root, "encryptedSessionKey", record.encryptedSessionKey());
            putIfPresent(root, "sessionCookieC", record.sessionCookieC());
            putIfPresent(root, "petTokenUtf8", record.petTokenUtf8());
            putIfPresent(root, "hbTokenUtf8", record.hbTokenUtf8());
            putIfPresent(root, "shortLivedTokenUtf8", record.shortLivedTokenUtf8());
            putIfPresent(root, "continuationKeyUtf8", record.continuationKeyUtf8());
            putIfPresent(root, "passwordResetKeyUtf8", record.passwordResetKeyUtf8());
            putIfPresent(root, "idmsDataUtf8", record.idmsDataUtf8());
            putIfPresent(root, "localDeviceUuidUtf8", record.localDeviceUuidUtf8());
            putIfPresent(root, "companionAnisetteUrlUtf8", record.companionAnisetteUrlUtf8());
            putIfPresent(root, "storefrontUtf8", record.storefrontUtf8());

            Map<String, TokenEntry> tokens = record.copyServiceTokens();
            try {
                LinkedHashMap<String, Object> tokenMap = new LinkedHashMap<>();
                for (Map.Entry<String, TokenEntry> entry : tokens.entrySet()) {
                    LinkedHashMap<String, Object> item = new LinkedHashMap<>();
                    item.put("v", entry.getValue().valueUtf8());
                    if (entry.getValue().lifetimeSeconds() != null) {
                        item.put("lt", entry.getValue().lifetimeSeconds());
                    }
                    if (entry.getValue().creationTimeMs() != null) {
                        item.put("ct", entry.getValue().creationTimeMs());
                    }
                    tokenMap.put(entry.getKey(), item);
                }
                root.put("serviceTokens", tokenMap);
            } finally {
                destroyTokenMap(tokens);
            }

            try {
                return AppleBinaryPropertyList.encodeBounded(root, MAX_PLAINTEXT_BYTES);
            } catch (IllegalArgumentException bad) {
                throw new IOException("Vault plaintext exceeds binary plist bounds", bad);
            }
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(root);
        }
    }

    static VaultRecord decodePlaintext(byte[] plaintext) throws IOException {
        if (plaintext == null || plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
            throw new IOException("Invalid Apple account vault plaintext length");
        }
        Object decoded;
        try {
            decoded = AppleBinaryPropertyList.decodeBounded(
                    plaintext, MAX_PLAINTEXT_BYTES, MAX_PLIST_OBJECTS, true);
        } catch (IllegalArgumentException bad) {
            throw new IOException("Invalid Apple account vault binary plist", bad);
        }
        LinkedHashMap<String, TokenEntry> serviceTokens = new LinkedHashMap<>();
        boolean ok = false;
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IOException("Vault plaintext root is not a dictionary");
            }
            Object rawSchema = map.get("schemaVersion");
            if (!(rawSchema instanceof Long schemaVal) || schemaVal.longValue() != SCHEMA_VERSION) {
                throw new IOException("Unsupported Apple account vault schema version");
            }
            Object rawUpdated = map.get("updatedAtEpochMs");
            if (!(rawUpdated instanceof Long updatedVal)
                    || updatedVal.longValue() < 0L
                    || updatedVal.longValue() > BridgeCodecSupport.MAX_EPOCH_MS) {
                throw new IOException("Invalid Apple account vault timestamp");
            }
            String anisetteMode = optionalStringField(map, "anisetteMode");
            String authType = optionalStringField(map, "authType");
            boolean sessionCookieIsString = false;
            Object rawCookieFlag = map.get("sessionCookieIsString");
            if (rawCookieFlag != null) {
                if (!(rawCookieFlag instanceof Boolean flag)) {
                    throw new IOException("Invalid sessionCookieIsString field");
                }
                sessionCookieIsString = flag.booleanValue();
            }

            byte[] appleIdUtf8 = optionalBytesField(map, "appleIdUtf8");
            byte[] altDsidUtf8 = optionalBytesField(map, "altDsidUtf8");
            byte[] dsidUtf8 = optionalBytesField(map, "dsidUtf8");
            byte[] gsIdmsTokenUtf8 = optionalBytesField(map, "gsIdmsTokenUtf8");
            byte[] sessionKeySk = optionalBytesField(map, "sessionKeySk");
            byte[] encryptedSessionKey = optionalBytesField(map, "encryptedSessionKey");
            byte[] sessionCookieC = optionalBytesField(map, "sessionCookieC");
            byte[] petTokenUtf8 = optionalBytesField(map, "petTokenUtf8");
            byte[] hbTokenUtf8 = optionalBytesField(map, "hbTokenUtf8");
            byte[] shortLivedTokenUtf8 = optionalBytesField(map, "shortLivedTokenUtf8");
            byte[] continuationKeyUtf8 = optionalBytesField(map, "continuationKeyUtf8");
            byte[] passwordResetKeyUtf8 = optionalBytesField(map, "passwordResetKeyUtf8");
            byte[] idmsDataUtf8 = optionalBytesField(map, "idmsDataUtf8");
            byte[] localDeviceUuidUtf8 = optionalBytesField(map, "localDeviceUuidUtf8");
            byte[] companionAnisetteUrlUtf8 = optionalBytesField(map, "companionAnisetteUrlUtf8");
            byte[] storefrontUtf8 = optionalBytesField(map, "storefrontUtf8");

            Object rawTokens = map.get("serviceTokens");
            if (rawTokens != null) {
                if (!(rawTokens instanceof Map<?, ?> tokensMap)) {
                    throw new IOException("Invalid vault serviceTokens field");
                }
                if (tokensMap.size() > MAX_SERVICE_TOKENS) {
                    throw new IOException("Vault serviceTokens exceeds limit");
                }
                for (Map.Entry<?, ?> entry : tokensMap.entrySet()) {
                    if (!(entry.getKey() instanceof String name)) {
                        throw new IOException("Invalid vault service token key");
                    }
                    validateTokenName(name);
                    if (!(entry.getValue() instanceof Map<?, ?> item)) {
                        throw new IOException("Invalid vault service token entry");
                    }
                    byte[] value = optionalBytesField(item, "v");
                    if (value == null || value.length == 0) {
                        throw new IOException("Missing vault service token value");
                    }
                    Long lt = optionalLongField(item, "lt");
                    Long ct = optionalLongField(item, "ct");
                    serviceTokens.put(name, new TokenEntry(value, lt, ct));
                }
            }

            VaultRecord record = new VaultRecord(
                    SCHEMA_VERSION,
                    updatedVal.longValue(),
                    anisetteMode,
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
                    companionAnisetteUrlUtf8,
                    serviceTokens,
                    storefrontUtf8);
            ok = true;
            return record;
        } catch (IllegalArgumentException bad) {
            throw new IOException("Malformed Apple account vault contents", bad);
        } finally {
            destroyTokenMap(serviceTokens);
            BoundedXmlPlistParser.wipeDecodedGraph(decoded);
        }
    }

    // -------------------------------------------------------------------------
    // AES-256-GCM Authenticated Container (AndroidKeyStore Compatible)
    // -------------------------------------------------------------------------

    static byte[] seal(
            VaultRecord record,
            SecretKey key,
            String scope,
            SecureRandom random) throws GeneralSecurityException, IOException {
        if (record == null || record.isDestroyed() || key == null || random == null) {
            throw new IllegalArgumentException("Vault seal inputs are invalid");
        }
        byte[] aad = buildAad(scope);
        byte[] plaintext = null;
        byte[] iv = new byte[IV_LENGTH];
        byte[] ciphertext = null;
        byte[] container = null;
        boolean ok = false;
        try {
            plaintext = encodePlaintext(record);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // AndroidKeyStore keys created with setRandomizedEncryptionRequired(true) reject
            // caller-supplied nonces; let the provider generate a 12-byte IV and store it.
            cipher.init(Cipher.ENCRYPT_MODE, key, random);
            byte[] providerIv = cipher.getIV();
            if (providerIv == null || providerIv.length != IV_LENGTH) {
                wipe(providerIv);
                throw new GeneralSecurityException("AES-GCM provider returned an invalid IV");
            }
            System.arraycopy(providerIv, 0, iv, 0, IV_LENGTH);
            wipe(providerIv);
            cipher.updateAAD(aad);
            ciphertext = cipher.doFinal(plaintext);
            container = buildContainer(iv, ciphertext);
            ok = true;
            return container;
        } finally {
            wipe(aad);
            wipe(plaintext);
            wipe(iv);
            wipe(ciphertext);
            if (!ok) {
                wipe(container);
            }
        }
    }

    static byte[] sealWithIv(
            VaultRecord record,
            SecretKey key,
            String scope,
            byte[] iv) throws GeneralSecurityException, IOException {
        if (record == null || record.isDestroyed()
                || key == null
                || iv == null || iv.length != IV_LENGTH) {
            throw new IllegalArgumentException("Vault sealWithIv inputs are invalid");
        }
        byte[] aad = buildAad(scope);
        byte[] plaintext = null;
        byte[] ciphertext = null;
        byte[] container = null;
        boolean ok = false;
        try {
            plaintext = encodePlaintext(record);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            cipher.updateAAD(aad);
            ciphertext = cipher.doFinal(plaintext);
            container = buildContainer(iv, ciphertext);
            ok = true;
            return container;
        } finally {
            wipe(aad);
            wipe(plaintext);
            wipe(ciphertext);
            if (!ok) {
                wipe(container);
            }
        }
    }

    static VaultRecord open(
            byte[] container,
            SecretKey key,
            String scope) throws GeneralSecurityException, IOException {
        if (container == null
                || container.length < MIN_CONTAINER_BYTES
                || container.length > MAX_CONTAINER_BYTES
                || key == null) {
            throw new GeneralSecurityException("Encrypted Apple account vault container size is invalid");
        }
        int magicDiff = 0;
        for (int i = 0; i < MAGIC.length; i++) {
            magicDiff |= (container[i] ^ MAGIC[i]);
        }
        if (magicDiff != 0) {
            throw new GeneralSecurityException("Encrypted Apple account vault magic is invalid");
        }
        int ivLength = container[MAGIC.length] & 0xFF;
        int ciphertextOffset = MAGIC.length + 1 + ivLength;
        if (ivLength != IV_LENGTH || ciphertextOffset + TAG_LENGTH_BYTES >= container.length) {
            throw new GeneralSecurityException("Encrypted Apple account vault IV or payload length is invalid");
        }

        byte[] aad = buildAad(scope);
        byte[] iv = Arrays.copyOfRange(container, MAGIC.length + 1, ciphertextOffset);
        byte[] plaintext = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            cipher.updateAAD(aad);
            plaintext = cipher.doFinal(
                    container, ciphertextOffset, container.length - ciphertextOffset);
            if (plaintext.length == 0 || plaintext.length > MAX_PLAINTEXT_BYTES) {
                throw new GeneralSecurityException("Decrypted Apple account vault size is out of bounds");
            }
            return decodePlaintext(plaintext);
        } finally {
            wipe(aad);
            wipe(iv);
            wipe(plaintext);
        }
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static byte[] buildAad(String scope) {
        if (scope == null || scope.isEmpty() || scope.length() > MAX_SCOPE_LEN) {
            throw new IllegalArgumentException("Invalid vault AAD scope");
        }
        for (int i = 0; i < scope.length(); i++) {
            char c = scope.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                throw new IllegalArgumentException("Vault AAD scope must be printable ASCII");
            }
        }
        byte[] scopeBytes = scope.getBytes(StandardCharsets.US_ASCII);
        byte[] aad = new byte[MAGIC.length + scopeBytes.length];
        System.arraycopy(MAGIC, 0, aad, 0, MAGIC.length);
        System.arraycopy(scopeBytes, 0, aad, MAGIC.length, scopeBytes.length);
        return aad;
    }

    private static byte[] buildContainer(byte[] iv, byte[] ciphertext) {
        byte[] output = new byte[MAGIC.length + 1 + iv.length + ciphertext.length];
        int pos = 0;
        System.arraycopy(MAGIC, 0, output, pos, MAGIC.length);
        pos += MAGIC.length;
        output[pos++] = (byte) iv.length;
        System.arraycopy(iv, 0, output, pos, iv.length);
        pos += iv.length;
        System.arraycopy(ciphertext, 0, output, pos, ciphertext.length);
        return output;
    }

    private static void putIfPresent(Map<String, Object> target, String key, byte[] val) {
        if (val != null && val.length > 0) {
            target.put(key, val);
        } else if (val != null) {
            wipe(val);
        }
    }

    private static byte[] cloneBoundedField(byte[] value) {
        if (value == null || value.length == 0) {
            return null;
        }
        if (value.length > MAX_FIELD_BYTES) {
            throw new IllegalArgumentException("Vault field exceeds maximum byte size");
        }
        return value.clone();
    }

    private static byte[] optionalBytesField(Map<?, ?> map, String key) throws IOException {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        if (!(val instanceof byte[] bytes) || bytes.length > MAX_FIELD_BYTES) {
            throw new IOException("Invalid vault binary field");
        }
        return bytes.length == 0 ? null : bytes;
    }

    private static String optionalStringField(Map<?, ?> map, String key) throws IOException {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        if (!(val instanceof String text)) {
            throw new IOException("Invalid vault string field");
        }
        try {
            validateOptionalEnumText(text, key);
        } catch (IllegalArgumentException bad) {
            throw new IOException("Invalid vault metadata field", bad);
        }
        return text;
    }

    private static Long optionalLongField(Map<?, ?> map, String key) throws IOException {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        if (!(val instanceof Long l)) {
            throw new IOException("Invalid vault integer field");
        }
        return l;
    }

    private static void validateOptionalEnumText(String text, String label) {
        if (text == null) {
            return;
        }
        if (text.isEmpty() || text.length() > MAX_ENUM_TEXT_LEN) {
            throw new IllegalArgumentException("Invalid vault " + label);
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-'
                    || c == '.';
            if (!ok) {
                throw new IllegalArgumentException("Invalid character in vault " + label);
            }
        }
    }

    static boolean isValidTokenName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_TOKEN_NAME_LEN) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-'
                    || c == ':';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void validateTokenName(String name) {
        if (!isValidTokenName(name)) {
            throw new IllegalArgumentException("Invalid vault service token name");
        }
    }

    private static void destroyTokenMap(Map<String, TokenEntry> map) {
        if (map == null) {
            return;
        }
        for (TokenEntry entry : map.values()) {
            if (entry != null) {
                entry.destroy();
            }
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
