package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Protobuf ({@code NSSAccountsInfoReqMsg} / {@code NSSAccountsInfoRespMsg}) and
 * {@code NSSecureCoding AKDevice} wire codec backing {@link WatchAccountsInfoCodec}.
 *
 * <p>Zero PII/device identifiers are ever allocated as Java {@code String} or {@code char[]}
 * during protobuf account decoding. Strictly Android API 33 compatible.</p>
 */
final class WatchAccountsInfoWireCodec {
    private static final int MAX_PROTO_DEPTH = 8;
    private static final int MAX_AK_DEVICE_OBJECTS = 256;

    private WatchAccountsInfoWireCodec() {
    }

    // -------------------------------------------------------------------------
    // Protobuf NSSAccountsInfoReqMsg (type 9) & NSSAccountsInfoRespMsg (type 10)
    // -------------------------------------------------------------------------

    static byte[] encodeAccountsInfoRequest(String optionalAccountType) {
        if (optionalAccountType == null) {
            return new byte[0];
        }
        if (!WatchAccountsInfoCodec.isValidAccountType(optionalAccountType)) {
            throw new IllegalArgumentException("Invalid Watch account type filter");
        }
        byte[] ascii = optionalAccountType.getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream out = new ByteArrayOutputStream(ascii.length + 4);
        out.write(0x0a); // field 1, wire type 2
        BoundedProtobufWire.writeVarint(out, ascii.length);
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
        if (payload.length > WatchAccountsInfoCodec.MAX_ACCOUNT_TYPE_LEN + 4) {
            return false;
        }
        try {
            BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(
                    payload, payload.length, WatchAccountsInfoCodec.MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
            boolean seenAccountType = false;
            while (reader.hasNext()) {
                int tag = reader.tag();
                if (tag != 0x0a || seenAccountType) {
                    return false;
                }
                seenAccountType = true;
                int len = reader.length();
                if (len < 1 || len > WatchAccountsInfoCodec.MAX_ACCOUNT_TYPE_LEN) {
                    return false;
                }
                int start = reader.offset;
                reader.advance(len);
                if (!WatchAccountsInfoCodec.isAsciiAccountTypeBytes(payload, start, len)) {
                    return false;
                }
            }
            return seenAccountType;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static WatchAccountsInfoCodec.ParsedAccountsInfoResponse decodeAccountsInfoResponse(byte[] payload) {
        if (payload == null || payload.length > WatchAccountsInfoCodec.MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid NSS AccountsInfo response size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(
                payload,
                WatchAccountsInfoCodec.MAX_PROTO_BYTES,
                WatchAccountsInfoCodec.MAX_PROTO_FIELDS,
                MAX_PROTO_DEPTH);
        List<WatchAccountsInfoCodec.AccountRecord> accounts = new ArrayList<>();
        WatchAccountsInfoCodec.WatchAkDevice watchDevice = null;
        boolean seenWatchDevice = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wireType = tag & 7;
                if (field == 1) {
                    BoundedProtobufWire.requireWireType(wireType, 2);
                    if (accounts.size() >= WatchAccountsInfoCodec.MAX_ACCOUNTS) {
                        throw new IllegalArgumentException("Too many Watch accounts in response");
                    }
                    accounts.add(decodeAccountInfo(reader.message()));
                } else if (field == 2) {
                    if (wireType != 2 || seenWatchDevice) {
                        throw new IllegalArgumentException("Invalid or duplicate Watch AKDevice field");
                    }
                    seenWatchDevice = true;
                    int len = reader.length();
                    if (len <= 0 || len > WatchAccountsInfoCodec.MAX_AK_DEVICE_BYTES) {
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
            return new WatchAccountsInfoCodec.ParsedAccountsInfoResponse(accounts, watchDevice);
        } catch (RuntimeException failure) {
            for (WatchAccountsInfoCodec.AccountRecord record : accounts) {
                record.destroy();
            }
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            throw failure;
        }
    }

    private static WatchAccountsInfoCodec.AccountRecord decodeAccountInfo(BoundedProtobufWire.Reader sub) {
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
                        BoundedProtobufWire.requireWireType(wireType, 2);
                        byte[] next = sub.nullableUtf8Bytes(WatchAccountsInfoCodec.MAX_ACCOUNT_FIELD_BYTES);
                        BridgeCodecSupport.wipe(identifierUtf8);
                        identifierUtf8 = next;
                    }
                    case 2 -> {
                        BoundedProtobufWire.requireWireType(wireType, 2);
                        byte[] next = sub.nullableUtf8Bytes(WatchAccountsInfoCodec.MAX_ACCOUNT_FIELD_BYTES);
                        BridgeCodecSupport.wipe(usernameUtf8);
                        usernameUtf8 = next;
                    }
                    case 3 -> {
                        BoundedProtobufWire.requireWireType(wireType, 2);
                        byte[] next = sub.nullableUtf8Bytes(WatchAccountsInfoCodec.MAX_ACCOUNT_FIELD_BYTES);
                        BridgeCodecSupport.wipe(dsidUtf8);
                        dsidUtf8 = next;
                    }
                    case 4 -> {
                        BoundedProtobufWire.requireWireType(wireType, 0);
                        authenticated = sub.bool();
                    }
                    case 5 -> {
                        BoundedProtobufWire.requireWireType(wireType, 2);
                        byte[] next = sub.nullableUtf8Bytes(WatchAccountsInfoCodec.MAX_ACCOUNT_FIELD_BYTES);
                        BridgeCodecSupport.wipe(altDsidUtf8);
                        altDsidUtf8 = next;
                    }
                    case 6 -> {
                        BoundedProtobufWire.requireWireType(wireType, 2);
                        int len = sub.length();
                        int start = sub.offset;
                        sub.advance(len);
                        if (len >= 1 && len <= WatchAccountsInfoCodec.MAX_ACCOUNT_TYPE_LEN
                                && WatchAccountsInfoCodec.isAsciiAccountTypeBytes(sub.data, start, len)) {
                            type = new String(sub.data, start, len, StandardCharsets.US_ASCII);
                        } else {
                            type = "unknown";
                        }
                    }
                    case 7 -> {
                        BoundedProtobufWire.requireWireType(wireType, 0);
                        primaryAccount = sub.bool();
                    }
                    case 8 -> {
                        BoundedProtobufWire.requireWireType(wireType, 0);
                        managed = sub.bool();
                    }
                    default -> sub.skip(tag);
                }
            }
            return WatchAccountsInfoCodec.AccountRecord.adopt(
                    type,
                    authenticated,
                    primaryAccount,
                    managed,
                    identifierUtf8,
                    usernameUtf8,
                    dsidUtf8,
                    altDsidUtf8);
        } catch (RuntimeException failure) {
            BridgeCodecSupport.wipe(identifierUtf8);
            BridgeCodecSupport.wipe(usernameUtf8);
            BridgeCodecSupport.wipe(dsidUtf8);
            BridgeCodecSupport.wipe(altDsidUtf8);
            throw failure;
        }
    }

    // -------------------------------------------------------------------------
    // NSSecureCoding AKDevice decoder (13 binary-verified keys)
    // -------------------------------------------------------------------------

    static WatchAccountsInfoCodec.WatchAkDevice decodeWatchAkDevice(byte[] bytes) {
        KeyedArchiverCodec.Archive archive = KeyedArchiverCodec.decodeArchive(
                bytes, WatchAccountsInfoCodec.MAX_AK_DEVICE_BYTES, MAX_AK_DEVICE_OBJECTS, true);
        byte[] uniqueDeviceIdentifier = null;
        byte[] provisioningDeviceIdentifier = null;
        byte[] serverFriendlyDescription = null;
        byte[] romAddress = null;
        byte[] mlbSerialNumber = null;
        byte[] modelNumber = null;
        try {
            KeyedArchiverCodec.DecodeBudget budget = new KeyedArchiverCodec.DecodeBudget(
                    MAX_AK_DEVICE_OBJECTS, WatchAccountsInfoCodec.MAX_AK_DEVICE_BYTES);
            budget.consumeNode();
            int rootUid = archive.topReference().value();
            budget.enterUid(rootUid);
            try {
                List<Object> objects = archive.objects();
                Map<String, Object> root = KeyedArchiverCodec.requireObjectDictionary(
                        objects, archive.topReference(), "AKDevice");
                KeyedArchiverCodec.requireExactClass(objects, root.get("$class"), "AKDevice");

                uniqueDeviceIdentifier = optionalWipeableUtf8Field(
                        objects, root, "_uniqueDeviceIdentifier",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);
                provisioningDeviceIdentifier = optionalWipeableUtf8Field(
                        objects, root, "_provisioningDeviceIdentifier",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);
                serverFriendlyDescription = optionalWipeableUtf8Field(
                        objects, root, "_serverFriendlyDescription",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);
                romAddress = optionalWipeableUtf8Field(
                        objects, root, "_ROMAddress",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);
                mlbSerialNumber = optionalWipeableUtf8Field(
                        objects, root, "_MLBSerialNumber",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);
                modelNumber = optionalWipeableUtf8Field(
                        objects, root, "_modelNumber",
                        WatchAccountsInfoCodec.MAX_DEVICE_TEXT_BYTES, budget);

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

                return WatchAccountsInfoCodec.WatchAkDevice.adopt(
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
                        linkType);
            } finally {
                budget.exitUid(rootUid);
            }
        } catch (RuntimeException failure) {
            BridgeCodecSupport.wipe(uniqueDeviceIdentifier);
            BridgeCodecSupport.wipe(provisioningDeviceIdentifier);
            BridgeCodecSupport.wipe(serverFriendlyDescription);
            BridgeCodecSupport.wipe(romAddress);
            BridgeCodecSupport.wipe(mlbSerialNumber);
            BridgeCodecSupport.wipe(modelNumber);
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
        WatchAccountsInfoCodec.validateNonPiiBoundedString(value, WatchAccountsInfoCodec.MAX_DEVICE_NON_PII_LEN);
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
            WatchAccountsInfoCodec.validateNonPiiBoundedString(
                    identifier, WatchAccountsInfoCodec.MAX_DEVICE_NON_PII_LEN);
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
}
