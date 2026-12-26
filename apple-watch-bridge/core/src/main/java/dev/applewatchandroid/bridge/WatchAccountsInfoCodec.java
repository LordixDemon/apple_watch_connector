package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Phase A1 codec for {@code NSSAccountsInfoReqMsg} (NSS protobuf type 9),
 * {@code NSSAccountsInfoRespMsg} (NSS protobuf type 10), embedded {@code NSSecureCoding}
 * {@code AKDevice}, and sanitized {@code BRIDGE_WATCH_ACCOUNTS_V1:} JSON snapshots.
 *
 * <p>Zero PII/device identifiers are ever allocated as Java {@code String} or {@code char[]}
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
    private static final int MAX_DEVICE_TEXT_BYTES = 1024;
    private static final int MAX_DEVICE_NON_PII_LEN = 64;
    private static final int MAX_AK_DEVICE_OBJECTS = 256;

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
    // Protobuf NSSAccountsInfoReqMsg (type 9) & NSSAccountsInfoRespMsg (type 10)
    // -------------------------------------------------------------------------

    static byte[] encodeAccountsInfoRequest(String optionalAccountType) {
        if (optionalAccountType == null) {
            return new byte[0];
        }
        if (!isValidAccountType(optionalAccountType)) {
            throw new IllegalArgumentException("Invalid Watch account type filter");
        }
        byte[] ascii = optionalAccountType.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream out = new ByteArrayOutputStream(ascii.length + 4);
        out.write(0x0a); // field 1, wire type 2
        writeVarint(out, ascii.length);
        out.write(ascii, 0, ascii.length);
        return out.toByteArray();
    }

    static boolean isValidAccountsInfoRequest(byte[] payload) {
        if (payload == null) {
            return false;
        }
        if (payload.length == 0) {
            return true;
        }
        if (payload.length > MAX_ACCOUNT_TYPE_LEN + 4) {
            return false;
        }
        try {
            ProtoReader reader = new ProtoReader(payload, payload.length, new int[] {0});
            boolean seenAccountType = false;
            while (reader.hasNext()) {
                int tag = reader.tag();
                if (tag != 0x0a || seenAccountType) {
                    return false;
                }
                seenAccountType = true;
                int len = reader.length();
                if (len < 1 || len > MAX_ACCOUNT_TYPE_LEN) {
                    return false;
                }
                int start = reader.offset;
                reader.advance(len);
                if (!isAsciiAccountTypeBytes(payload, start, len)) {
                    return false;
                }
            }
            return seenAccountType;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static ParsedAccountsInfoResponse decodeAccountsInfoResponse(byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid NSS AccountsInfo response size");
        }
        int[] fields = new int[] {0};
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, fields);
        List<AccountRecord> accounts = new ArrayList<>();
        WatchAkDevice watchDevice = null;
        boolean seenWatchDevice = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wireType = tag & 7;
                if (field == 1) {
                    if (wireType != 2) {
                        throw new IllegalArgumentException("Invalid NSS AccountsInfo account wire type");
                    }
                    if (accounts.size() >= MAX_ACCOUNTS) {
                        throw new IllegalArgumentException("Too many Watch accounts in response");
                    }
                    ProtoReader sub = reader.message();
                    accounts.add(decodeAccountInfo(sub));
                } else if (field == 2) {
                    if (wireType != 2 || seenWatchDevice) {
                        throw new IllegalArgumentException("Invalid or duplicate Watch AKDevice field");
                    }
                    seenWatchDevice = true;
                    int len = reader.length();
                    if (len <= 0 || len > MAX_AK_DEVICE_BYTES) {
                        throw new IllegalArgumentException("Invalid Watch AKDevice archive length");
                    }
                    byte[] akBytes = reader.copyBytes(len);
                    try {
                        watchDevice = decodeWatchAkDevice(akBytes);
                    } finally {
                        Arrays.fill(akBytes, (byte) 0);
                    }
                } else {
                    reader.skip(tag);
                }
            }
            return new ParsedAccountsInfoResponse(accounts, watchDevice);
        } catch (RuntimeException failure) {
            for (AccountRecord record : accounts) {
                record.destroy();
            }
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            throw failure;
        }
    }

    private static AccountRecord decodeAccountInfo(ProtoReader sub) {
        byte[] identifierUtf8 = null;
        byte[] usernameUtf8 = null;
        byte[] dsidUtf8 = null;
        byte[] altDsidUtf8 = null;
        boolean authenticated = false;
        boolean primaryAccount = false;
        boolean managed = false;
        String type = "unknown";
        try {
            while (sub.hasNext()) {
                int tag = sub.tag();
                int field = tag >>> 3;
                int wireType = tag & 7;
                switch (field) {
                    case 1 -> {
                        if (wireType != 2) {
                            throw new IllegalArgumentException("Invalid Watch account field wire type");
                        }
                        byte[] next = sub.copyValidatedUtf8Bytes(MAX_ACCOUNT_FIELD_BYTES);
                        wipe(identifierUtf8);
                        identifierUtf8 = next;
                    }
                    case 2 -> {
                        if (wireType != 2) {
                            throw new IllegalArgumentException("Invalid Watch account field wire type");
                        }
                        byte[] next = sub.copyValidatedUtf8Bytes(MAX_ACCOUNT_FIELD_BYTES);
                        wipe(usernameUtf8);
                        usernameUtf8 = next;
                    }
                    case 3 -> {
                        if (wireType != 2) {
                            throw new IllegalArgumentException("Invalid Watch account field wire type");
                        }
                        byte[] next = sub.copyValidatedUtf8Bytes(MAX_ACCOUNT_FIELD_BYTES);
                        wipe(dsidUtf8);
                        dsidUtf8 = next;
                    }
                    case 4 -> {
                        if (wireType != 0) {
                            throw new IllegalArgumentException("Invalid Watch account flag wire type");
                        }
                        authenticated = sub.strictBool();
                    }
                    case 5 -> {
                        if (wireType != 2) {
                            throw new IllegalArgumentException("Invalid Watch account field wire type");
                        }
                        byte[] next = sub.copyValidatedUtf8Bytes(MAX_ACCOUNT_FIELD_BYTES);
                        wipe(altDsidUtf8);
                        altDsidUtf8 = next;
                    }
                    case 6 -> {
                        if (wireType != 2) {
                            throw new IllegalArgumentException("Invalid Watch account type wire type");
                        }
                        int len = sub.length();
                        int start = sub.offset;
                        sub.advance(len);
                        if (len >= 1 && len <= MAX_ACCOUNT_TYPE_LEN
                                && isAsciiAccountTypeBytes(sub.data, start, len)) {
                            type = new String(sub.data, start, len, StandardCharsets.US_ASCII);
                        } else {
                            type = "unknown";
                        }
                    }
                    case 7 -> {
                        if (wireType != 0) {
                            throw new IllegalArgumentException("Invalid Watch account flag wire type");
                        }
                        primaryAccount = sub.strictBool();
                    }
                    case 8 -> {
                        if (wireType != 0) {
                            throw new IllegalArgumentException("Invalid Watch account flag wire type");
                        }
                        managed = sub.strictBool();
                    }
                    default -> sub.skip(tag);
                }
            }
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
        } catch (RuntimeException failure) {
            wipe(identifierUtf8);
            wipe(usernameUtf8);
            wipe(dsidUtf8);
            wipe(altDsidUtf8);
            throw failure;
        }
    }

    // -------------------------------------------------------------------------
    // NSSecureCoding AKDevice decoder (13 binary-verified keys)
    // -------------------------------------------------------------------------

    static WatchAkDevice decodeWatchAkDevice(byte[] bytes) {
        KeyedArchiverCodec.Archive archive = KeyedArchiverCodec.decodeArchive(
                bytes, MAX_AK_DEVICE_BYTES, MAX_AK_DEVICE_OBJECTS, true);
        byte[] uniqueDeviceIdentifier = null;
        byte[] provisioningDeviceIdentifier = null;
        byte[] serverFriendlyDescription = null;
        byte[] romAddress = null;
        byte[] mlbSerialNumber = null;
        byte[] modelNumber = null;
        try {
            KeyedArchiverCodec.DecodeBudget budget =
                    new KeyedArchiverCodec.DecodeBudget(MAX_AK_DEVICE_OBJECTS, MAX_AK_DEVICE_BYTES);
            budget.consumeNode();
            int rootUid = archive.topReference().value();
            budget.enterUid(rootUid);
            try {
                List<Object> objects = archive.objects();
                Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                        objects, archive.topReference(), "AKDevice");
                KeyedArchiverCodec.requireExactClass(objects, root.get("$class"), "AKDevice");

                uniqueDeviceIdentifier = optionalWipeableUtf8Field(
                        objects, root, "_uniqueDeviceIdentifier", MAX_DEVICE_TEXT_BYTES, budget);
                provisioningDeviceIdentifier = optionalWipeableUtf8Field(
                        objects, root, "_provisioningDeviceIdentifier", MAX_DEVICE_TEXT_BYTES, budget);
                serverFriendlyDescription = optionalWipeableUtf8Field(
                        objects, root, "_serverFriendlyDescription", MAX_DEVICE_TEXT_BYTES, budget);
                romAddress = optionalWipeableUtf8Field(
                        objects, root, "_ROMAddress", MAX_DEVICE_TEXT_BYTES, budget);
                mlbSerialNumber = optionalWipeableUtf8Field(
                        objects, root, "_MLBSerialNumber", MAX_DEVICE_TEXT_BYTES, budget);
                modelNumber = optionalWipeableUtf8Field(
                        objects, root, "_modelNumber", MAX_DEVICE_TEXT_BYTES, budget);

                String color = optionalBoundedNonPiiString(objects, root, "_color", budget);
                String enclosureColor = optionalBoundedNonPiiString(objects, root, "_enclosureColor", budget);
                String localeIdentifier = optionalLocaleIdentifier(objects, root.get("_locale"), budget);

                Long coverGlassColor = KeyedArchiverCodec.optionalIntegralField(
                        objects, root.get("_coverGlassColor"), "AKDevice coverGlassColor");
                Long housingColor = KeyedArchiverCodec.optionalIntegralField(
                        objects, root.get("_housingColor"), "AKDevice housingColor");
                Long backingColor = KeyedArchiverCodec.optionalIntegralField(
                        objects, root.get("_backingColor"), "AKDevice backingColor");
                Long linkType = KeyedArchiverCodec.optionalIntegralField(
                        objects, root.get("_linkType"), "AKDevice linkType");

                return new WatchAkDevice(
                        uniqueDeviceIdentifier,
                        provisioningDeviceIdentifier,
                        serverFriendlyDescription,
                        romAddress,
                        mlbSerialNumber,
                        modelNumber,
                        color,
                        enclosureColor,
                        localeIdentifier,
                        coverGlassColor,
                        housingColor,
                        backingColor,
                        linkType,
                        true);
            } finally {
                budget.exitUid(rootUid);
            }
        } catch (RuntimeException failure) {
            wipe(uniqueDeviceIdentifier);
            wipe(provisioningDeviceIdentifier);
            wipe(serverFriendlyDescription);
            wipe(romAddress);
            wipe(mlbSerialNumber);
            wipe(modelNumber);
            throw failure;
        } finally {
            archive.wipeByteArrays();
        }
    }

    private static byte[] optionalWipeableUtf8Field(
            List<Object> objects,
            Map<String, Object> root,
            String key,
            int maxUtf8Bytes,
            KeyedArchiverCodec.DecodeBudget budget) {
        Object ref = root.get(key);
        if (ref == null || KeyedArchiverCodec.isNullReference(objects, ref)) {
            return null;
        }
        if (ref instanceof AppleBinaryPropertyList.Uid uid) {
            Object resolved = KeyedArchiverCodec.resolveObject(objects, uid, "AKDevice field");
            if (KeyedArchiverCodec.isNsNullObject(objects, resolved)) {
                return null;
            }
        }
        String value = KeyedArchiverCodec.optionalStringField(objects, root, key, "AKDevice field", budget);
        if (value == null || value.isEmpty()) {
            return null;
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > maxUtf8Bytes) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("AKDevice field exceeds maximum byte length");
        }
        return utf8;
    }

    private static String optionalBoundedNonPiiString(
            List<Object> objects,
            Map<String, Object> root,
            String key,
            KeyedArchiverCodec.DecodeBudget budget) {
        Object ref = root.get(key);
        if (ref == null || KeyedArchiverCodec.isNullReference(objects, ref)) {
            return null;
        }
        if (ref instanceof AppleBinaryPropertyList.Uid uid) {
            Object resolved = KeyedArchiverCodec.resolveObject(objects, uid, "AKDevice attribute");
            if (KeyedArchiverCodec.isNsNullObject(objects, resolved)) {
                return null;
            }
        }
        String value = KeyedArchiverCodec.optionalStringField(objects, root, key, "AKDevice attribute", budget);
        if (value == null || value.isEmpty()) {
            return null;
        }
        validateNonPiiBoundedString(value, MAX_DEVICE_NON_PII_LEN);
        return value;
    }

    private static String optionalLocaleIdentifier(
            List<Object> objects,
            Object ref,
            KeyedArchiverCodec.DecodeBudget budget) {
        if (ref == null || KeyedArchiverCodec.isNullReference(objects, ref)) {
            return null;
        }
        AppleBinaryPropertyList.Uid uid = KeyedArchiverCodec.requireUid(ref, "AKDevice locale");
        Object resolved = KeyedArchiverCodec.resolveObject(objects, uid, "AKDevice locale");
        if (KeyedArchiverCodec.isNsNullObject(objects, resolved)) {
            return null;
        }
        budget.consumeNode();
        budget.enterUid(uid.value());
        try {
            Map<String, Object> localeMap = KeyedArchiverCodec.requireDictionary(resolved, "AKDevice locale");
            requireLocaleSubclass(objects, localeMap.get("$class"));
            String identifier = KeyedArchiverCodec.optionalStringField(
                    objects, localeMap, "NS.identifier", "NSLocale identifier", budget);
            if (identifier == null || identifier.isEmpty()) {
                return null;
            }
            validateNonPiiBoundedString(identifier, MAX_DEVICE_NON_PII_LEN);
            return identifier;
        } finally {
            budget.exitUid(uid.value());
        }
    }

    private static void requireLocaleSubclass(List<Object> objects, Object classRef) {
        Map<String, Object> descriptor = KeyedArchiverCodec.requireObjectDictionary(
                objects, classRef, "NSLocale class descriptor");
        if (descriptor.size() != 2 || !(descriptor.get("$classname") instanceof String className)
                || className.isEmpty()) {
            throw new IllegalArgumentException("AKDevice locale class descriptor is invalid");
        }
        List<Object> classes = KeyedArchiverCodec.requireList(descriptor.get("$classes"), "NSLocale hierarchy");
        if (classes.isEmpty()
                || !className.equals(classes.get(0))
                || !classes.contains("NSLocale")
                || !classes.contains("NSObject")) {
            throw new IllegalArgumentException("AKDevice locale class hierarchy is invalid");
        }
        for (Object item : classes) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("AKDevice locale class hierarchy is malformed");
            }
        }
    }

    private static void validateNonPiiBoundedString(String value, int maxLen) {
        if (value.length() > maxLen) {
            throw new IllegalArgumentException("AKDevice attribute exceeds maximum length");
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException("AKDevice attribute contains control character");
            }
        }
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
            wipe(uniqueDeviceIdentifierUtf8);
            wipe(provisioningDeviceIdentifierUtf8);
            wipe(serverFriendlyDescriptionUtf8);
            wipe(romAddressUtf8);
            wipe(mlbSerialNumberUtf8);
            wipe(modelNumberUtf8);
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
            wipe(identifierUtf8);
            wipe(usernameUtf8);
            wipe(dsidUtf8);
            wipe(altDsidUtf8);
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
        byte[] utf8 = encodeJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("Watch accounts JSON exceeds maximum size");
        }
        return utf8;
    }

    static Snapshot decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty Watch accounts JSON");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeUtf8(utf8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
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
    // Pure byte-level RFC 3629 UTF-8 validator & scalar validators
    // -------------------------------------------------------------------------

    static boolean isValidUtf8(byte[] data, int offset, int length) {
        if (data == null || offset < 0 || length < 0 || offset + length > data.length) {
            return false;
        }
        int i = offset;
        int end = offset + length;
        while (i < end) {
            int b0 = data[i] & 0xff;
            if (b0 <= 0x7f) {
                i++;
            } else if (b0 >= 0xc2 && b0 <= 0xdf) {
                if (i + 1 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                if ((b1 & 0xc0) != 0x80) return false;
                i += 2;
            } else if (b0 == 0xe0) {
                if (i + 2 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                if (b1 < 0xa0 || b1 > 0xbf || (b2 & 0xc0) != 0x80) return false;
                i += 3;
            } else if ((b0 >= 0xe1 && b0 <= 0xec) || b0 == 0xee || b0 == 0xef) {
                if (i + 2 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                if ((b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80) return false;
                i += 3;
            } else if (b0 == 0xed) {
                if (i + 2 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                if (b1 < 0x80 || b1 > 0x9f || (b2 & 0xc0) != 0x80) return false;
                i += 3;
            } else if (b0 == 0xf0) {
                if (i + 3 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                int b3 = data[i + 3] & 0xff;
                if (b1 < 0x90 || b1 > 0xbf || (b2 & 0xc0) != 0x80 || (b3 & 0xc0) != 0x80) return false;
                i += 4;
            } else if (b0 >= 0xf1 && b0 <= 0xf3) {
                if (i + 3 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                int b3 = data[i + 3] & 0xff;
                if ((b1 & 0xc0) != 0x80 || (b2 & 0xc0) != 0x80 || (b3 & 0xc0) != 0x80) return false;
                i += 4;
            } else if (b0 == 0xf4) {
                if (i + 3 >= end) return false;
                int b1 = data[i + 1] & 0xff;
                int b2 = data[i + 2] & 0xff;
                int b3 = data[i + 3] & 0xff;
                if (b1 < 0x80 || b1 > 0x8f || (b2 & 0xc0) != 0x80 || (b3 & 0xc0) != 0x80) return false;
                i += 4;
            } else {
                return false;
            }
        }
        return true;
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
        if (value == null || value.isEmpty() || value.length() > MAX_ERROR_CODE_LEN) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiAccountTypeBytes(byte[] data, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            int b = data[i] & 0xff;
            if (!isAccountTypeChar((char) b)) {
                return false;
            }
        }
        return true;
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
        if (ms < 0L || ms > BridgeCodecSupport.MAX_EPOCH_MS) {
            throw new IllegalArgumentException("Invalid Watch accounts timestamp");
        }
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

    private static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write(((int) cur & 0x7f) | 0x80);
            cur >>>= 7;
        }
        out.write((int) cur);
    }

    private static final class ProtoReader {
        final byte[] data;
        final int end;
        final int[] fields;
        int offset;

        ProtoReader(byte[] data, int maxBytes, int[] fields) {
            if (data == null || data.length > maxBytes) {
                throw new IllegalArgumentException("Invalid NSS AccountsInfo protobuf length");
            }
            this.data = data;
            this.offset = 0;
            this.end = data.length;
            this.fields = fields;
        }

        private ProtoReader(byte[] data, int offset, int end, int[] fields) {
            this.data = data;
            this.offset = offset;
            this.end = end;
            this.fields = fields;
        }

        boolean hasNext() {
            return offset < end;
        }

        int tag() {
            if (++fields[0] > MAX_PROTO_FIELDS) {
                throw new IllegalArgumentException("Too many NSS AccountsInfo protobuf fields");
            }
            long raw = varint();
            if (raw <= 0L || raw > 0xffffffffL || (raw >>> 3) == 0L) {
                throw new IllegalArgumentException("Invalid NSS AccountsInfo protobuf tag");
            }
            return (int) raw;
        }

        long varint() {
            long result = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int b = data[offset++] & 0xff;
                if (shift == 63 && (b & 0xfe) != 0) {
                    throw new IllegalArgumentException("NSS AccountsInfo protobuf varint overflow");
                }
                result |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
            }
            throw new IllegalArgumentException("Invalid NSS AccountsInfo protobuf varint");
        }

        boolean strictBool() {
            long value = varint();
            if (value == 0L) {
                return false;
            }
            if (value == 1L) {
                return true;
            }
            throw new IllegalArgumentException("Invalid NSS AccountsInfo boolean value");
        }

        int length() {
            long len = varint();
            if (len < 0L || len > end - offset) {
                throw new IllegalArgumentException("Truncated NSS AccountsInfo protobuf field");
            }
            return (int) len;
        }

        void advance(int len) {
            require(len);
            offset += len;
        }

        ProtoReader message() {
            int len = length();
            ProtoReader sub = new ProtoReader(data, offset, offset + len, fields);
            offset += len;
            return sub;
        }

        byte[] copyBytes(int len) {
            require(len);
            byte[] copy = new byte[len];
            System.arraycopy(data, offset, copy, 0, len);
            offset += len;
            return copy;
        }

        byte[] copyValidatedUtf8Bytes(int maxLen) {
            int len = length();
            if (len > maxLen) {
                throw new IllegalArgumentException("Watch account UTF-8 field exceeds maximum length");
            }
            if (!isValidUtf8(data, offset, len)) {
                throw new IllegalArgumentException("Watch account UTF-8 field is malformed");
            }
            if (len == 0) {
                return null;
            }
            return copyBytes(len);
        }

        void skip(int tag) {
            switch (tag & 7) {
                case 0 -> varint();
                case 1 -> advance(8);
                case 2 -> advance(length());
                case 5 -> advance(4);
                default -> throw new IllegalArgumentException("Unsupported NSS AccountsInfo wire type");
            }
        }

        void require(int size) {
            if (size < 0 || end - offset < size) {
                throw new IllegalArgumentException("Truncated NSS AccountsInfo protobuf");
            }
        }
    }
}
