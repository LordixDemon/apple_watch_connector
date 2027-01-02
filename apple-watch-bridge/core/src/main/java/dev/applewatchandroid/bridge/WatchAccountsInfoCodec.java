package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Phase A1 codec facade for {@code NSSAccountsInfoReqMsg} (NSS protobuf type 9),
 * {@code NSSAccountsInfoRespMsg} (NSS protobuf type 10), embedded {@code NSSecureCoding}
 * {@code AKDevice}, and sanitized {@code BRIDGE_WATCH_ACCOUNTS_V1:} JSON snapshots.
 *
 * <p>Protobuf and {@code AKDevice} wire decoders live in {@link WatchAccountsInfoWireCodec}.
 * Zero PII/device identifiers are ever allocated as Java {@code String} or {@code char[]}
 * during protobuf account decoding, or emitted in exception messages, {@code toString()},
 * or serialized JSON snapshots. Strictly Android API 33 compatible.</p>
 */
final class WatchAccountsInfoCodec {
    static final int VERSION = 1;
    static final String BRIDGE_PREFIX = "BRIDGE_WATCH_ACCOUNTS_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_WATCH_ACCOUNTS_V1:";
    static final String COMMAND_REFRESH = "REQUEST_WATCH_ACCOUNTS";
    static final String COMMAND_FETCH_ANISETTE = "REQUEST_WATCH_ANISETTE";
    static final String COMMAND_FETCH_AUTH_MATERIAL = "REQUEST_WATCH_AUTH_MATERIAL";

    static final int MAX_PROTO_BYTES = 128 * 1024;
    static final int MAX_PROTO_FIELDS = 4096;
    static final int MAX_AK_DEVICE_BYTES = 64 * 1024;
    static final int MAX_JSON_BYTES = 16 * 1024;
    static final int MAX_ACCOUNTS = 32;
    static final int MAX_ACCOUNT_FIELD_BYTES = 1024;
    static final int MAX_ACCOUNT_TYPE_LEN = 128;
    static final int MAX_ERROR_CODE_LEN = 64;
    static final int MAX_DEVICE_TEXT_BYTES = 1024;
    static final int MAX_DEVICE_NON_PII_LEN = 64;

    private static final byte[] LOCAL_ITUNES_USERNAME_ASCII =
            "local".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LEGACY_LOCAL_ITUNES_ID_ASCII =
            "ituneslocal-421a04ea-479a-4e46-b49d-556f7144518d".getBytes(StandardCharsets.US_ASCII);

    private static final Set<String> SNAPSHOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAtMs",
            "accounts",
            "watchDevicePresent",
            "watchDeviceObservedAtMs",
            "anisettePresent",
            "anisetteObservedAtMs",
            "anisetteExpiresAtMs",
            "lastErrorCode");

    private static final Set<String> ACCOUNT_SUMMARY_KEYS = Set.of(
            "type",
            "authenticated",
            "primaryAccount",
            "managed",
            "identifierPresent",
            "usernamePresent",
            "dsidPresent",
            "altDsidPresent");

    private WatchAccountsInfoCodec() {
    }

    static boolean isCommand(String line) {
        return COMMAND_REFRESH.equals(line)
                || COMMAND_FETCH_ANISETTE.equals(line)
                || COMMAND_FETCH_AUTH_MATERIAL.equals(line);
    }

    // -------------------------------------------------------------------------
    // Wire Codec Facades (delegate to WatchAccountsInfoWireCodec)
    // -------------------------------------------------------------------------

    static byte[] encodeAccountsInfoRequest(String optionalAccountType) {
        return WatchAccountsInfoWireCodec.encodeAccountsInfoRequest(optionalAccountType);
    }

    static boolean isValidAccountsInfoRequest(byte[] payload) {
        return WatchAccountsInfoWireCodec.isValidAccountsInfoRequest(payload);
    }

    static ParsedAccountsInfoResponse decodeAccountsInfoResponse(byte[] payload) {
        return WatchAccountsInfoWireCodec.decodeAccountsInfoResponse(payload);
    }

    static WatchAkDevice decodeWatchAkDevice(byte[] bytes) {
        return WatchAccountsInfoWireCodec.decodeWatchAkDevice(bytes);
    }

    // -------------------------------------------------------------------------
    // Models: WatchAkDevice, AccountRecord, ParsedAccountsInfoResponse, AccountSummary, Snapshot
    // -------------------------------------------------------------------------

    static final class WatchAkDevice implements AutoCloseable {
        private final byte[] uniqueDeviceIdentifierUtf8;
        private final byte[] provisioningDeviceIdentifierUtf8;
        private final byte[] serverFriendlyDescriptionUtf8;
        private final byte[] romAddressUtf8;
        private final byte[] mlbSerialNumberUtf8;
        private final byte[] modelNumberUtf8;
        private final String color;
        private final String enclosureColor;
        private final String localeIdentifier;
        private final Long coverGlassColor;
        private final Long housingColor;
        private final Long backingColor;
        private final Long linkType;
        private boolean destroyed;

        WatchAkDevice(
                byte[] uniqueDeviceIdentifierUtf8,
                byte[] provisioningDeviceIdentifierUtf8,
                byte[] serverFriendlyDescriptionUtf8,
                byte[] romAddressUtf8,
                byte[] mlbSerialNumberUtf8,
                byte[] modelNumberUtf8,
                String color,
                String enclosureColor,
                String localeIdentifier,
                Long coverGlassColor,
                Long housingColor,
                Long backingColor,
                Long linkType) {
            this(
                    cloneBounded(uniqueDeviceIdentifierUtf8, MAX_DEVICE_TEXT_BYTES),
                    cloneBounded(provisioningDeviceIdentifierUtf8, MAX_DEVICE_TEXT_BYTES),
                    cloneBounded(serverFriendlyDescriptionUtf8, MAX_DEVICE_TEXT_BYTES),
                    cloneBounded(romAddressUtf8, MAX_DEVICE_TEXT_BYTES),
                    cloneBounded(mlbSerialNumberUtf8, MAX_DEVICE_TEXT_BYTES),
                    cloneBounded(modelNumberUtf8, MAX_DEVICE_TEXT_BYTES),
                    color,
                    enclosureColor,
                    localeIdentifier,
                    coverGlassColor,
                    housingColor,
                    backingColor,
                    linkType,
                    true);
        }

        static WatchAkDevice adopt(
                byte[] uniqueDeviceIdentifierUtf8,
                byte[] provisioningDeviceIdentifierUtf8,
                byte[] serverFriendlyDescriptionUtf8,
                byte[] romAddressUtf8,
                byte[] mlbSerialNumberUtf8,
                byte[] modelNumberUtf8,
                String color,
                String enclosureColor,
                String localeIdentifier,
                Long coverGlassColor,
                Long housingColor,
                Long backingColor,
                Long linkType) {
            return new WatchAkDevice(
                    uniqueDeviceIdentifierUtf8,
                    provisioningDeviceIdentifierUtf8,
                    serverFriendlyDescriptionUtf8,
                    romAddressUtf8,
                    mlbSerialNumberUtf8,
                    modelNumberUtf8,
                    color,
                    enclosureColor,
                    localeIdentifier,
                    coverGlassColor,
                    housingColor,
                    backingColor,
                    linkType,
                    true);
        }

        private WatchAkDevice(
                byte[] uniqueDeviceIdentifierUtf8,
                byte[] provisioningDeviceIdentifierUtf8,
                byte[] serverFriendlyDescriptionUtf8,
                byte[] romAddressUtf8,
                byte[] mlbSerialNumberUtf8,
                byte[] modelNumberUtf8,
                String color,
                String enclosureColor,
                String localeIdentifier,
                Long coverGlassColor,
                Long housingColor,
                Long backingColor,
                Long linkType,
                boolean takeOwnership) {
            if (color != null) validateNonPiiBoundedString(color, MAX_DEVICE_NON_PII_LEN);
            if (enclosureColor != null) validateNonPiiBoundedString(enclosureColor, MAX_DEVICE_NON_PII_LEN);
            if (localeIdentifier != null) validateNonPiiBoundedString(localeIdentifier, MAX_DEVICE_NON_PII_LEN);
            this.uniqueDeviceIdentifierUtf8 = uniqueDeviceIdentifierUtf8;
            this.provisioningDeviceIdentifierUtf8 = provisioningDeviceIdentifierUtf8;
            this.serverFriendlyDescriptionUtf8 = serverFriendlyDescriptionUtf8;
            this.romAddressUtf8 = romAddressUtf8;
            this.mlbSerialNumberUtf8 = mlbSerialNumberUtf8;
            this.modelNumberUtf8 = modelNumberUtf8;
            this.color = color;
            this.enclosureColor = enclosureColor;
            this.localeIdentifier = localeIdentifier;
            this.coverGlassColor = coverGlassColor;
            this.housingColor = housingColor;
            this.backingColor = backingColor;
            this.linkType = linkType;
        }

        byte[] uniqueDeviceIdentifierUtf8() { return copyIfAlive(uniqueDeviceIdentifierUtf8); }
        byte[] provisioningDeviceIdentifierUtf8() { return copyIfAlive(provisioningDeviceIdentifierUtf8); }
        byte[] serverFriendlyDescriptionUtf8() { return copyIfAlive(serverFriendlyDescriptionUtf8); }
        byte[] romAddressUtf8() { return copyIfAlive(romAddressUtf8); }
        byte[] mlbSerialNumberUtf8() { return copyIfAlive(mlbSerialNumberUtf8); }
        byte[] modelNumberUtf8() { return copyIfAlive(modelNumberUtf8); }
        String color() { return destroyed ? null : color; }
        String enclosureColor() { return destroyed ? null : enclosureColor; }
        String localeIdentifier() { return destroyed ? null : localeIdentifier; }
        Long coverGlassColor() { return destroyed ? null : coverGlassColor; }
        Long housingColor() { return destroyed ? null : housingColor; }
        Long backingColor() { return destroyed ? null : backingColor; }
        Long linkType() { return destroyed ? null : linkType; }
        boolean isDestroyed() { return destroyed; }

        WatchAkDevice copy() {
            if (destroyed) {
                throw new IllegalStateException("WatchAkDevice is destroyed");
            }
            return new WatchAkDevice(
                    uniqueDeviceIdentifierUtf8,
                    provisioningDeviceIdentifierUtf8,
                    serverFriendlyDescriptionUtf8,
                    romAddressUtf8,
                    mlbSerialNumberUtf8,
                    modelNumberUtf8,
                    color,
                    enclosureColor,
                    localeIdentifier,
                    coverGlassColor,
                    housingColor,
                    backingColor,
                    linkType);
        }

        void destroy() {
            destroyed = true;
            BridgeCodecSupport.wipe(uniqueDeviceIdentifierUtf8);
            BridgeCodecSupport.wipe(provisioningDeviceIdentifierUtf8);
            BridgeCodecSupport.wipe(serverFriendlyDescriptionUtf8);
            BridgeCodecSupport.wipe(romAddressUtf8);
            BridgeCodecSupport.wipe(mlbSerialNumberUtf8);
            BridgeCodecSupport.wipe(modelNumberUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "WatchAkDevice[values withheld]";
        }

        private byte[] copyIfAlive(byte[] field) {
            return destroyed || field == null ? null : field.clone();
        }
    }

    static final class AccountRecord implements AutoCloseable {
        private final String type;
        private final boolean authenticated;
        private final boolean primaryAccount;
        private final boolean managed;
        private final byte[] identifierUtf8;
        private final byte[] usernameUtf8;
        private final byte[] dsidUtf8;
        private final byte[] altDsidUtf8;
        private boolean destroyed;

        AccountRecord(
                String type,
                boolean authenticated,
                boolean primaryAccount,
                boolean managed,
                byte[] identifierUtf8,
                byte[] usernameUtf8,
                byte[] dsidUtf8,
                byte[] altDsidUtf8) {
            this(
                    type,
                    authenticated,
                    primaryAccount,
                    managed,
                    cloneBounded(identifierUtf8, MAX_ACCOUNT_FIELD_BYTES),
                    cloneBounded(usernameUtf8, MAX_ACCOUNT_FIELD_BYTES),
                    cloneBounded(dsidUtf8, MAX_ACCOUNT_FIELD_BYTES),
                    cloneBounded(altDsidUtf8, MAX_ACCOUNT_FIELD_BYTES),
                    true);
        }

        static AccountRecord adopt(
                String type,
                boolean authenticated,
                boolean primaryAccount,
                boolean managed,
                byte[] identifierUtf8,
                byte[] usernameUtf8,
                byte[] dsidUtf8,
                byte[] altDsidUtf8) {
            return new AccountRecord(
                    type,
                    authenticated,
                    primaryAccount,
                    managed,
                    identifierUtf8,
                    usernameUtf8,
                    dsidUtf8,
                    altDsidUtf8,
                    true);
        }

        private AccountRecord(
                String type,
                boolean authenticated,
                boolean primaryAccount,
                boolean managed,
                byte[] identifierUtf8,
                byte[] usernameUtf8,
                byte[] dsidUtf8,
                byte[] altDsidUtf8,
                boolean takeOwnership) {
            this.type = isValidAccountType(type) ? type : "unknown";
            this.authenticated = authenticated;
            this.primaryAccount = primaryAccount;
            this.managed = managed;
            this.identifierUtf8 = identifierUtf8;
            this.usernameUtf8 = usernameUtf8;
            this.dsidUtf8 = dsidUtf8;
            this.altDsidUtf8 = altDsidUtf8;
        }

        String type() { return type; }
        boolean authenticated() { return authenticated; }
        boolean primaryAccount() { return primaryAccount; }
        boolean managed() { return managed; }
        byte[] identifierUtf8() { return copyIfAlive(identifierUtf8); }
        byte[] usernameUtf8() { return copyIfAlive(usernameUtf8); }
        byte[] dsidUtf8() { return copyIfAlive(dsidUtf8); }
        byte[] altDsidUtf8() { return copyIfAlive(altDsidUtf8); }
        boolean isDestroyed() { return destroyed; }

        /**
         * Returns {@code true} iff this record is Apple's built-in unauthenticated watchOS
         * {@code com.apple.account.iTunesStore} {@code "local"} placeholder account.
         *
         * <p>Intentionally permits {@code dsidUtf8} to be present or absent because live
         * watchOS 10.1.1 emits the placeholder with {@code hasDsid=true, hasAltDsid=false,
         * authenticated=false}. Uses constant-time comparison on wiped ASCII-lowercase
         * scratch arrays with zero {@code String} allocations on PII bytes.</p>
         */
        boolean isLocalITunesStorePlaceholder() {
            if (destroyed
                    || !WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE.equals(type)
                    || authenticated
                    || primaryAccount
                    || managed
                    || (altDsidUtf8 != null && altDsidUtf8.length > 0)) {
                return false;
            }
            if (constantTimeAsciiEqualsLowercase(usernameUtf8, LOCAL_ITUNES_USERNAME_ASCII)) {
                return true;
            }
            return constantTimeAsciiEqualsLowercase(identifierUtf8, LEGACY_LOCAL_ITUNES_ID_ASCII)
                    && (usernameUtf8 == null
                            || usernameUtf8.length == 0
                            || constantTimeAsciiEqualsLowercase(usernameUtf8, LOCAL_ITUNES_USERNAME_ASCII));
        }

        private static boolean constantTimeAsciiEqualsLowercase(byte[] raw, byte[] expectedLowercase) {
            if (raw == null || raw.length == 0) {
                return false;
            }
            byte[] lower = new byte[raw.length];
            try {
                for (int i = 0; i < raw.length; i++) {
                    int b = raw[i] & 0xff;
                    lower[i] = (byte) ((b >= 'A' && b <= 'Z') ? (b + ('a' - 'A')) : b);
                }
                return MessageDigest.isEqual(lower, expectedLowercase);
            } finally {
                BridgeCodecSupport.wipe(lower);
            }
        }

        AccountSummary toSummary() {
            return new AccountSummary(
                    type,
                    authenticated,
                    primaryAccount,
                    managed,
                    !destroyed && identifierUtf8 != null && identifierUtf8.length > 0,
                    !destroyed && usernameUtf8 != null && usernameUtf8.length > 0,
                    !destroyed && dsidUtf8 != null && dsidUtf8.length > 0,
                    !destroyed && altDsidUtf8 != null && altDsidUtf8.length > 0);
        }

        AccountRecord copy() {
            if (destroyed) {
                throw new IllegalStateException("AccountRecord is destroyed");
            }
            return new AccountRecord(
                    type,
                    authenticated,
                    primaryAccount,
                    managed,
                    identifierUtf8,
                    usernameUtf8,
                    dsidUtf8,
                    altDsidUtf8);
        }

        void destroy() {
            destroyed = true;
            BridgeCodecSupport.wipe(identifierUtf8);
            BridgeCodecSupport.wipe(usernameUtf8);
            BridgeCodecSupport.wipe(dsidUtf8);
            BridgeCodecSupport.wipe(altDsidUtf8);
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "AccountRecord[type=" + type + ", values withheld]";
        }

        private byte[] copyIfAlive(byte[] field) {
            return destroyed || field == null ? null : field.clone();
        }
    }

    static final class ParsedAccountsInfoResponse implements AutoCloseable {
        private final List<AccountRecord> accounts;
        private final WatchAkDevice watchDevice;

        ParsedAccountsInfoResponse(List<AccountRecord> accounts, WatchAkDevice watchDevice) {
            this.accounts = Collections.unmodifiableList(new ArrayList<>(accounts));
            this.watchDevice = watchDevice;
        }

        List<AccountRecord> accounts() {
            return accounts;
        }

        WatchAkDevice watchDevice() {
            return watchDevice;
        }

        void destroy() {
            for (AccountRecord record : accounts) {
                record.destroy();
            }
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
            return "ParsedAccountsInfoResponse[accounts=" + accounts.size()
                    + ", watchDevicePresent=" + (watchDevice != null) + "]";
        }
    }

    record AccountSummary(
            String type,
            boolean authenticated,
            boolean primaryAccount,
            boolean managed,
            boolean identifierPresent,
            boolean usernamePresent,
            boolean dsidPresent,
            boolean altDsidPresent) {
        AccountSummary {
            if (!isValidAccountType(type)) {
                throw new IllegalArgumentException("Invalid Watch account summary type");
            }
        }
    }

    record Snapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAtMs,
            List<AccountSummary> accounts,
            boolean watchDevicePresent,
            long watchDeviceObservedAtMs,
            boolean anisettePresent,
            long anisetteObservedAtMs,
            long anisetteExpiresAtMs,
            String lastErrorCode) {
        Snapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch accounts snapshot version");
            }
            Objects.requireNonNull(pair, "Missing Watch accounts pair");
            Objects.requireNonNull(epoch, "Missing Watch accounts epoch");
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid Watch accounts revision");
            }
            validateEpochMs(observedAtMs);
            accounts = accounts == null ? List.of() : List.copyOf(accounts);
            if (accounts.size() > MAX_ACCOUNTS) {
                throw new IllegalArgumentException("Too many Watch account summaries");
            }
            for (AccountSummary item : accounts) {
                if (item == null) {
                    throw new IllegalArgumentException("Null Watch account summary");
                }
            }
            validateEpochMs(watchDeviceObservedAtMs);
            validateEpochMs(anisetteObservedAtMs);
            validateEpochMs(anisetteExpiresAtMs);
            if (lastErrorCode != null && !isValidErrorCode(lastErrorCode)) {
                throw new IllegalArgumentException("Invalid Watch accounts error code");
            }
        }
    }

    // -------------------------------------------------------------------------
    // Public Sanitized JSON Codec
    // -------------------------------------------------------------------------

    static String encodeJson(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Watch accounts snapshot");
        }
        StringBuilder out = new StringBuilder(512);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"pair\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.pair().toString());
        out.append(",\"epoch\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.epoch().toString());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"observedAtMs\":").append(snapshot.observedAtMs());
        out.append(",\"accounts\":[");
        List<AccountSummary> accounts = snapshot.accounts();
        for (int i = 0; i < accounts.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            AccountSummary entry = accounts.get(i);
            out.append("{\"type\":");
            BridgeCodecSupport.appendJsonString(out, entry.type());
            out.append(",\"authenticated\":").append(entry.authenticated());
            out.append(",\"primaryAccount\":").append(entry.primaryAccount());
            out.append(",\"managed\":").append(entry.managed());
            out.append(",\"identifierPresent\":").append(entry.identifierPresent());
            out.append(",\"usernamePresent\":").append(entry.usernamePresent());
            out.append(",\"dsidPresent\":").append(entry.dsidPresent());
            out.append(",\"altDsidPresent\":").append(entry.altDsidPresent());
            out.append('}');
        }
        out.append("],\"watchDevicePresent\":").append(snapshot.watchDevicePresent());
        out.append(",\"watchDeviceObservedAtMs\":").append(snapshot.watchDeviceObservedAtMs());
        out.append(",\"anisettePresent\":").append(snapshot.anisettePresent());
        out.append(",\"anisetteObservedAtMs\":").append(snapshot.anisetteObservedAtMs());
        out.append(",\"anisetteExpiresAtMs\":").append(snapshot.anisetteExpiresAtMs());
        if (snapshot.lastErrorCode() != null) {
            out.append(",\"lastErrorCode\":");
            BridgeCodecSupport.appendJsonString(out, snapshot.lastErrorCode());
        }
        out.append('}');
        String json = out.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Watch accounts JSON exceeds maximum size");
        }
        return json;
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        return BridgeCodecSupport.encodeBoundedJsonUtf8(
                encodeJson(snapshot), MAX_JSON_BYTES, "Watch accounts JSON");
    }

    static Snapshot decodeJson(String json) {
        return BridgeCodecSupport.decodeJsonString(
                json, MAX_JSON_BYTES, WatchAccountsInfoCodec::decodeUtf8);
    }

    static Snapshot decodeUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid Watch accounts JSON length");
        }
        Object raw = BoundedJson.decode(utf8, MAX_JSON_BYTES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(raw, "Watch accounts snapshot");
        BridgeCodecSupport.requireAllowedKeys(root, SNAPSHOT_KEYS, "Watch accounts snapshot");

        int version = BridgeCodecSupport.requireInt(root, "version");
        UUID pair = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long observedAtMs = BridgeCodecSupport.requireLong(root, "observedAtMs");

        Object accountsRaw = root.get("accounts");
        if (!(accountsRaw instanceof List<?> accountList) || accountList.size() > MAX_ACCOUNTS) {
            throw new IllegalArgumentException("Invalid Watch accounts list");
        }
        List<AccountSummary> accounts = new ArrayList<>(accountList.size());
        for (Object item : accountList) {
            Map<?, ?> entry = BridgeCodecSupport.requireObject(item, "Watch account summary");
            BridgeCodecSupport.requireAllowedKeys(entry, ACCOUNT_SUMMARY_KEYS, "Watch account summary");
            accounts.add(new AccountSummary(
                    BridgeCodecSupport.requireString(entry, "type"),
                    BridgeCodecSupport.requireBoolean(entry, "authenticated"),
                    BridgeCodecSupport.requireBoolean(entry, "primaryAccount"),
                    BridgeCodecSupport.requireBoolean(entry, "managed"),
                    BridgeCodecSupport.requireBoolean(entry, "identifierPresent"),
                    BridgeCodecSupport.requireBoolean(entry, "usernamePresent"),
                    BridgeCodecSupport.requireBoolean(entry, "dsidPresent"),
                    BridgeCodecSupport.requireBoolean(entry, "altDsidPresent")));
        }

        boolean watchDevicePresent = BridgeCodecSupport.requireBoolean(root, "watchDevicePresent");
        long watchDeviceObservedAtMs = BridgeCodecSupport.requireLong(root, "watchDeviceObservedAtMs");
        boolean anisettePresent = BridgeCodecSupport.requireBoolean(root, "anisettePresent");
        long anisetteObservedAtMs = BridgeCodecSupport.requireLong(root, "anisetteObservedAtMs");
        long anisetteExpiresAtMs = BridgeCodecSupport.requireLong(root, "anisetteExpiresAtMs");
        String lastErrorCode = BridgeCodecSupport.optionalString(root, "lastErrorCode");

        return new Snapshot(
                version,
                pair,
                epoch,
                revision,
                observedAtMs,
                accounts,
                watchDevicePresent,
                watchDeviceObservedAtMs,
                anisettePresent,
                anisetteObservedAtMs,
                anisetteExpiresAtMs,
                lastErrorCode);
    }

    // -------------------------------------------------------------------------
    // UTF-8 & Scalar Validators
    // -------------------------------------------------------------------------

    static boolean isValidUtf8(byte[] data, int offset, int length) {
        return AppleBinaryPropertyList.isValidUtf8(data, offset, length);
    }

    static boolean isValidAccountType(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_ACCOUNT_TYPE_LEN) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!isAccountTypeChar(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    static boolean isValidErrorCode(String value) {
        return BridgeCodecSupport.isUppercaseIdentifier(value, MAX_ERROR_CODE_LEN);
    }

    static boolean isAsciiAccountTypeBytes(byte[] data, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            int b = data[i] & 0xff;
            if (!isAccountTypeChar((char) b)) {
                return false;
            }
        }
        return true;
    }

    static void validateNonPiiBoundedString(String value, int maxLen) {
        if (value.length() > maxLen) {
            throw new IllegalArgumentException("AKDevice attribute exceeds maximum length");
        }
        BridgeCodecSupport.rejectIsoControl(value, "AKDevice attribute");
    }

    private static boolean isAccountTypeChar(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '.'
                || c == '_'
                || c == '-';
    }

    private static void validateEpochMs(long ms) {
        BridgeCodecSupport.requireValidEpochMs(ms, "Watch accounts timestamp");
    }

    private static byte[] cloneBounded(byte[] source, int maxBytes) {
        if (source == null || source.length == 0) {
            return null;
        }
        if (source.length > maxBytes) {
            throw new IllegalArgumentException("Watch account field exceeds maximum length");
        }
        return source.clone();
    }
}
