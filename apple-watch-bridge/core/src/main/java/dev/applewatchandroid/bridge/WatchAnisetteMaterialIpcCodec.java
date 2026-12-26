package dev.applewatchandroid.bridge;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Private one-shot binary-plist IPC envelope carrying Watch {@code AKDevice} and ephemeral
 * hardware Anisette data between the Android child HAL ({@code :hci} / root {@code app_process})
 * and the Android app process ({@code OperationalWatchService}).
 *
 * <p>NEVER emitted on Desktop (which uses an in-JVM listener) and hard-rejected by
 * {@code LinuxProtocolOutput} and Rust {@code state.rs}. Every sensitive field is stored in
 * wipeable {@code byte[]} containers and cleared unconditionally in {@code finally}.
 * Strictly Android API 33 compatible.</p>
 */
final class WatchAnisetteMaterialIpcCodec {
    static final String PREFIX = "BRIDGE_WATCH_ANISETTE_MATERIAL_V1:";
    static final int VERSION = 1;
    static final int MAX_FRAME = 16 * 1024;
    static final int MAX_PLIST_OBJECTS = 256;
    static final int MAX_ERROR_CODE_LEN = 48;
    private static final int MAX_DEVICE_FIELD_BYTES = 1024;
    private static final int MAX_DEVICE_ATTR_LEN = 64;

    private static final Set<String> ROOT_KEYS = Set.of(
            "v",
            "pair",
            "epoch",
            "requestId",
            "ok",
            "errorCode",
            "watchDevice",
            "anisette");

    private static final Set<String> WATCH_DEVICE_KEYS = Set.of(
            "udid",
            "provId",
            "sfd",
            "rom",
            "mlb",
            "model",
            "color",
            "enclosureColor",
            "locale",
            "coverGlassColor",
            "housingColor",
            "backingColor",
            "linkType");

    private static final Set<String> ANISETTE_KEYS = Set.of(
            "mid",
            "otp",
            "rinfo");

    private WatchAnisetteMaterialIpcCodec() {
    }

    static final class Material implements AutoCloseable {
        private final int version;
        private final UUID pair;
        private final UUID epoch;
        private final UUID requestId;
        private final boolean ok;
        private final String errorCode;
        private final WatchAccountsInfoCodec.WatchAkDevice watchDevice;
        private final WatchAnisetteCodec.AnisetteData anisette;
        private boolean destroyed;

        Material(
                int version,
                UUID pair,
                UUID epoch,
                UUID requestId,
                boolean ok,
                String errorCode,
                WatchAccountsInfoCodec.WatchAkDevice watchDevice,
                WatchAnisetteCodec.AnisetteData anisette) {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Watch auth material IPC version");
            }
            Objects.requireNonNull(pair, "Missing Watch auth material pair");
            Objects.requireNonNull(epoch, "Missing Watch auth material epoch");
            Objects.requireNonNull(requestId, "Missing Watch auth material requestId");
            if (errorCode != null && !isValidErrorCode(errorCode)) {
                throw new IllegalArgumentException("Invalid Watch auth material errorCode");
            }
            WatchAccountsInfoCodec.WatchAkDevice deviceCopy = null;
            WatchAnisetteCodec.AnisetteData anisetteCopy = null;
            boolean success = false;
            try {
                if (watchDevice != null) {
                    deviceCopy = watchDevice.copy();
                }
                if (anisette != null) {
                    anisetteCopy = anisette.copy();
                }
                success = true;
            } finally {
                if (!success) {
                    if (deviceCopy != null) {
                        deviceCopy.destroy();
                    }
                    if (anisetteCopy != null) {
                        anisetteCopy.destroy();
                    }
                }
            }
            this.version = version;
            this.pair = pair;
            this.epoch = epoch;
            this.requestId = requestId;
            this.ok = ok;
            this.errorCode = errorCode;
            this.watchDevice = deviceCopy;
            this.anisette = anisetteCopy;
        }

        static Material success(
                UUID pair,
                UUID epoch,
                UUID requestId,
                WatchAccountsInfoCodec.WatchAkDevice watchDevice,
                WatchAnisetteCodec.AnisetteData anisette) {
            return new Material(VERSION, pair, epoch, requestId, true, null, watchDevice, anisette);
        }

        static Material failure(UUID pair, UUID epoch, UUID requestId, String errorCode) {
            String safeCode = isValidErrorCode(errorCode) ? errorCode : "ANISETTE_FAILED";
            return new Material(VERSION, pair, epoch, requestId, false, safeCode, null, null);
        }

        int version() { return version; }
        UUID pair() { return pair; }
        UUID epoch() { return epoch; }
        UUID requestId() { return requestId; }
        boolean ok() { return ok; }
        String errorCode() { return errorCode; }
        boolean isDestroyed() { return destroyed; }

        WatchAccountsInfoCodec.WatchAkDevice copyWatchDevice() {
            return destroyed || watchDevice == null ? null : watchDevice.copy();
        }

        WatchAnisetteCodec.AnisetteData copyAnisette() {
            return destroyed || anisette == null ? null : anisette.copy();
        }

        void destroy() {
            destroyed = true;
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            if (anisette != null) {
                anisette.destroy();
            }
        }

        @Override
        public void close() {
            destroy();
        }

        @Override
        public String toString() {
            return "WatchAnisetteMaterial[values withheld]";
        }
    }

    static byte[] encode(Material material) {
        if (material == null || material.isDestroyed()) {
            throw new IllegalArgumentException("Watch auth material is absent or destroyed");
        }
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        try {
            root.put("v", Long.valueOf(material.version()));
            root.put("pair", material.pair().toString());
            root.put("epoch", material.epoch().toString());
            root.put("requestId", material.requestId().toString());
            root.put("ok", Boolean.valueOf(material.ok()));
            if (material.errorCode() != null) {
                root.put("errorCode", material.errorCode());
            }
            if (material.watchDevice != null && !material.watchDevice.isDestroyed()) {
                LinkedHashMap<String, Object> dev = new LinkedHashMap<>();
                putIfNonEmpty(dev, "udid", material.watchDevice.uniqueDeviceIdentifierUtf8());
                putIfNonEmpty(dev, "provId", material.watchDevice.provisioningDeviceIdentifierUtf8());
                putIfNonEmpty(dev, "sfd", material.watchDevice.serverFriendlyDescriptionUtf8());
                putIfNonEmpty(dev, "rom", material.watchDevice.romAddressUtf8());
                putIfNonEmpty(dev, "mlb", material.watchDevice.mlbSerialNumberUtf8());
                putIfNonEmpty(dev, "model", material.watchDevice.modelNumberUtf8());
                if (material.watchDevice.color() != null) {
                    dev.put("color", material.watchDevice.color());
                }
                if (material.watchDevice.enclosureColor() != null) {
                    dev.put("enclosureColor", material.watchDevice.enclosureColor());
                }
                if (material.watchDevice.localeIdentifier() != null) {
                    dev.put("locale", material.watchDevice.localeIdentifier());
                }
                if (material.watchDevice.coverGlassColor() != null) {
                    dev.put("coverGlassColor", material.watchDevice.coverGlassColor());
                }
                if (material.watchDevice.housingColor() != null) {
                    dev.put("housingColor", material.watchDevice.housingColor());
                }
                if (material.watchDevice.backingColor() != null) {
                    dev.put("backingColor", material.watchDevice.backingColor());
                }
                if (material.watchDevice.linkType() != null) {
                    dev.put("linkType", material.watchDevice.linkType());
                }
                root.put("watchDevice", dev);
            }
            if (material.anisette != null && !material.anisette.isDestroyed()) {
                LinkedHashMap<String, Object> anis = new LinkedHashMap<>();
                anis.put("mid", material.anisette.machineIdUtf8());
                anis.put("otp", material.anisette.oneTimePasswordUtf8());
                anis.put("rinfo", Long.valueOf(material.anisette.routingInfo()));
                root.put("anisette", anis);
            }
            byte[] encoded = AppleBinaryPropertyList.encodeBounded(root, MAX_FRAME);
            if (encoded.length > MAX_FRAME) {
                wipe(encoded);
                throw new IllegalArgumentException("Watch auth material IPC frame exceeds limit");
            }
            return encoded;
        } finally {
            BoundedXmlPlistParser.wipeDecodedGraph(root);
        }
    }

    static Material decode(byte[] frame) {
        if (frame == null || frame.length == 0 || frame.length > MAX_FRAME) {
            throw new IllegalArgumentException("Invalid Watch auth material IPC frame size");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(
                frame, MAX_FRAME, MAX_PLIST_OBJECTS, true);
        WatchAccountsInfoCodec.WatchAkDevice watchDevice = null;
        WatchAnisetteCodec.AnisetteData anisette = null;
        try {
            if (!(decoded instanceof Map<?, ?> root)) {
                throw new IllegalArgumentException("Watch auth material IPC root is not a dictionary");
            }
            requireAllowedKeys(root, ROOT_KEYS, "Watch auth material IPC");
            if (!Long.valueOf(VERSION).equals(root.get("v"))) {
                throw new IllegalArgumentException("Unsupported Watch auth material IPC version");
            }
            UUID pair = requireCanonicalUuid(root.get("pair"), "pair");
            UUID epoch = requireCanonicalUuid(root.get("epoch"), "epoch");
            UUID requestId = requireCanonicalUuid(root.get("requestId"), "requestId");
            Object rawOk = root.get("ok");
            if (!(rawOk instanceof Boolean okFlag)) {
                throw new IllegalArgumentException("Missing Watch auth material ok flag");
            }
            String errorCode = optionalErrorCode(root.get("errorCode"));

            Object rawDevice = root.get("watchDevice");
            if (rawDevice != null) {
                if (!(rawDevice instanceof Map<?, ?> devMap)) {
                    throw new IllegalArgumentException("Invalid Watch auth material watchDevice field");
                }
                watchDevice = decodeWatchDevice(devMap);
            }

            Object rawAnisette = root.get("anisette");
            if (rawAnisette != null) {
                if (!(rawAnisette instanceof Map<?, ?> anisMap)) {
                    throw new IllegalArgumentException("Invalid Watch auth material anisette field");
                }
                anisette = decodeAnisette(anisMap);
            }

            return new Material(
                    VERSION,
                    pair,
                    epoch,
                    requestId,
                    okFlag.booleanValue(),
                    errorCode,
                    watchDevice,
                    anisette);
        } finally {
            if (watchDevice != null) {
                watchDevice.destroy();
            }
            if (anisette != null) {
                anisette.destroy();
            }
            BoundedXmlPlistParser.wipeDecodedGraph(decoded);
        }
    }

    private static WatchAccountsInfoCodec.WatchAkDevice decodeWatchDevice(Map<?, ?> dev) {
        requireAllowedKeys(dev, WATCH_DEVICE_KEYS, "Watch auth material watchDevice");
        byte[] udid = optionalBytes(dev.get("udid"), MAX_DEVICE_FIELD_BYTES);
        byte[] provId = optionalBytes(dev.get("provId"), MAX_DEVICE_FIELD_BYTES);
        byte[] sfd = optionalBytes(dev.get("sfd"), MAX_DEVICE_FIELD_BYTES);
        byte[] rom = optionalBytes(dev.get("rom"), MAX_DEVICE_FIELD_BYTES);
        byte[] mlb = optionalBytes(dev.get("mlb"), MAX_DEVICE_FIELD_BYTES);
        byte[] model = optionalBytes(dev.get("model"), MAX_DEVICE_FIELD_BYTES);
        String color = optionalBoundedString(dev.get("color"), MAX_DEVICE_ATTR_LEN);
        String enclosureColor = optionalBoundedString(dev.get("enclosureColor"), MAX_DEVICE_ATTR_LEN);
        String locale = optionalBoundedString(dev.get("locale"), MAX_DEVICE_ATTR_LEN);
        Long coverGlassColor = optionalLong(dev.get("coverGlassColor"));
        Long housingColor = optionalLong(dev.get("housingColor"));
        Long backingColor = optionalLong(dev.get("backingColor"));
        Long linkType = optionalLong(dev.get("linkType"));
        return new WatchAccountsInfoCodec.WatchAkDevice(
                udid,
                provId,
                sfd,
                rom,
                mlb,
                model,
                color,
                enclosureColor,
                locale,
                coverGlassColor,
                housingColor,
                backingColor,
                linkType);
    }

    private static WatchAnisetteCodec.AnisetteData decodeAnisette(Map<?, ?> anis) {
        requireAllowedKeys(anis, ANISETTE_KEYS, "Watch auth material anisette");
        byte[] mid = optionalBytes(anis.get("mid"), WatchAnisetteCodec.MAX_FIELD_BYTES);
        byte[] otp = optionalBytes(anis.get("otp"), WatchAnisetteCodec.MAX_FIELD_BYTES);
        if (mid == null || mid.length == 0 || otp == null || otp.length == 0) {
            throw new IllegalArgumentException("Watch auth material anisette missing mid or otp");
        }
        long rinfo = requireUnsigned64(anis.get("rinfo"));
        return new WatchAnisetteCodec.AnisetteData(mid, otp, rinfo);
    }

    private static long requireUnsigned64(Object raw) {
        if (raw instanceof Long l) {
            return l.longValue();
        }
        if (raw instanceof BigInteger bi) {
            if (bi.signum() < 0 || bi.bitLength() > 64) {
                throw new IllegalArgumentException("Watch auth material rinfo out of unsigned 64-bit range");
            }
            return bi.longValue();
        }
        throw new IllegalArgumentException("Watch auth material rinfo is missing or invalid");
    }

    static boolean isValidErrorCode(String code) {
        if (code == null || code.isEmpty() || code.length() > MAX_ERROR_CODE_LEN) {
            return false;
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static void requireAllowedKeys(Map<?, ?> map, Set<String> allowed, String label) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw new IllegalArgumentException("Unexpected field in " + label);
            }
        }
    }

    private static UUID requireCanonicalUuid(Object raw, String label) {
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException("Missing UUID field: " + label);
        }
        return BridgeCodecSupport.parseCanonicalUuid(text);
    }

    private static String optionalErrorCode(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text) || !isValidErrorCode(text)) {
            throw new IllegalArgumentException("Invalid Watch auth material errorCode");
        }
        return text;
    }

    private static String optionalBoundedString(Object raw, int maxLen) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text) || text.isEmpty() || text.length() > maxLen) {
            throw new IllegalArgumentException("Invalid Watch auth material attribute string");
        }
        BridgeCodecSupport.rejectIsoControl(text, "watchDevice");
        return text;
    }

    private static Long optionalLong(Object raw) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Long l)) {
            throw new IllegalArgumentException("Invalid Watch auth material integer field");
        }
        return l;
    }

    private static byte[] optionalBytes(Object raw, int maxBytes) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof byte[] bytes) || bytes.length > maxBytes) {
            throw new IllegalArgumentException("Invalid Watch auth material binary field");
        }
        if (bytes.length == 0) {
            return null;
        }
        if (!WatchAccountsInfoCodec.isValidUtf8(bytes, 0, bytes.length)) {
            throw new IllegalArgumentException("Watch auth material binary field is not valid UTF-8");
        }
        return bytes;
    }

    private static void putIfNonEmpty(Map<String, Object> target, String key, byte[] val) {
        if (val != null && val.length > 0) {
            target.put(key, val);
        } else {
            wipe(val);
        }
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) {
            Arrays.fill(bytes, (byte) 0);
        }
    }
}
