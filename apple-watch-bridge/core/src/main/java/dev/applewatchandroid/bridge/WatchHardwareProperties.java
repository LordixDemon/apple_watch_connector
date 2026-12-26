package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Verified NanoRegistry Class-C hardware identity properties
 * ({@code serialNumber}, {@code bluetoothMACAddress}, {@code WIFIMACAddress},
 * and internal-only {@code UDID}).
 *
 * <p>Values are never logged to {@code BridgeJournal} or {@code protocol.log}
 * and are cleared on disconnect. {@code UDID} stays strictly inside the JVM
 * bridge/runtime for pre-flight provisioning-profile validation and is never
 * forwarded to desktop stdout or Companion UI state.</p>
 */
final class WatchHardwareProperties {
    static final String PREFIX = "WATCH_DEVICE_PROPERTIES_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_DEVICE_PROPERTIES_V1:";
    static final int MAX_JSON_BYTES = 1024;
    static final int MAX_SERIAL_LENGTH = 64;

    private static final String KEY_SERIAL = "serialNumber";
    private static final String KEY_BT_MAC = "bluetoothMACAddress";
    private static final String KEY_WIFI_MAC = "WIFIMACAddress";
    private static final String KEY_UDID = "UDID";

    record Properties(String serialNumber, String bluetoothAddress, String wifiAddress, String udid) {
        Properties {
            if (serialNumber != null) serialNumber = validateSerial(serialNumber);
            if (bluetoothAddress != null) bluetoothAddress = normalizeMac(bluetoothAddress);
            if (wifiAddress != null) wifiAddress = normalizeMac(wifiAddress);
            if (udid != null) udid = validateUdid(udid);
        }

        Properties(String serialNumber, String bluetoothAddress, String wifiAddress) {
            this(serialNumber, bluetoothAddress, wifiAddress, null);
        }

        boolean isEmpty() {
            return serialNumber == null && bluetoothAddress == null && wifiAddress == null && udid == null;
        }

        Properties merge(Properties newer) {
            if (newer == null || newer.isEmpty()) return this;
            return new Properties(
                    newer.serialNumber != null ? newer.serialNumber : serialNumber,
                    newer.bluetoothAddress != null ? newer.bluetoothAddress : bluetoothAddress,
                    newer.wifiAddress != null ? newer.wifiAddress : wifiAddress,
                    newer.udid != null ? newer.udid : udid);
        }

        @Override
        public String toString() {
            return "WatchHardwareProperties[values withheld]";
        }
    }

    private WatchHardwareProperties() { }

    static Properties fromSnapshot(NanoRegistryPropertyCodec.PropertiesChanged snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing registry snapshot");
        }
        String serial = null;
        String btMac = null;
        String wifiMac = null;
        String udid = null;
        Set<String> seen = new HashSet<>();
        for (NanoRegistryPropertyCodec.Property property : snapshot.properties) {
            if (!Set.of(KEY_SERIAL, KEY_BT_MAC, KEY_WIFI_MAC, KEY_UDID).contains(property.name)) {
                continue;
            }
            if (!seen.add(property.name)) {
                throw new IllegalArgumentException("Duplicate hardware property");
            }
            NanoRegistryPropertyCodec.PropertyValue value = property.value;
            if (value == null || value.isError || (value.hasIsSet && !value.isSet)) {
                continue;
            }
            switch (property.name) {
                case KEY_SERIAL -> serial = parseSerialOrNull(value);
                case KEY_BT_MAC -> btMac = parseMacOrNull(value);
                case KEY_WIFI_MAC -> wifiMac = parseMacOrNull(value);
                case KEY_UDID -> udid = parseUdidOrNull(value);
                default -> { }
            }
        }
        return new Properties(serial, btMac, wifiMac, udid);
    }

    static String encodeJson(Properties props) {
        if (props == null || props.isEmpty()) {
            throw new IllegalArgumentException("No hardware properties to encode");
        }
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        if (props.serialNumber() != null) {
            out.append("\"serialNumber\":");
            appendJsonString(out, props.serialNumber());
            first = false;
        }
        if (props.bluetoothAddress() != null) {
            if (!first) out.append(',');
            out.append("\"bluetoothAddress\":");
            appendJsonString(out, props.bluetoothAddress());
            first = false;
        }
        if (props.wifiAddress() != null) {
            if (!first) out.append(',');
            out.append("\"wifiAddress\":");
            appendJsonString(out, props.wifiAddress());
            first = false;
        }
        if (props.udid() != null) {
            if (!first) out.append(',');
            out.append("\"udid\":");
            appendJsonString(out, props.udid());
        }
        out.append('}');
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Hardware properties JSON exceeds limit");
        }
        return encoded;
    }

    static Properties decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Missing hardware properties JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (raw.length > MAX_JSON_BYTES) {
                throw new IllegalArgumentException("Hardware properties JSON exceeds limit");
            }
            Object decoded = BoundedJson.decode(raw, MAX_JSON_BYTES);
            if (!(decoded instanceof Map<?, ?> map) || map.isEmpty() || map.size() > 4) {
                throw new IllegalArgumentException("Invalid hardware properties object");
            }
            for (Object key : map.keySet()) {
                if (!(key instanceof String name)
                        || !Set.of("serialNumber", "bluetoothAddress", "wifiAddress", "udid").contains(name)) {
                    throw new IllegalArgumentException("Unexpected hardware property field");
                }
            }
            String serial = optionalString(map, "serialNumber");
            String bt = optionalString(map, "bluetoothAddress");
            String wifi = optionalString(map, "wifiAddress");
            String udid = optionalString(map, "udid");
            Properties props = new Properties(serial, bt, wifi, udid);
            if (props.isEmpty()) {
                throw new IllegalArgumentException("Empty hardware properties object");
            }
            return props;
        } finally {
            java.util.Arrays.fill(raw, (byte) 0);
        }
    }

    private static String optionalString(Map<?, ?> map, String key) {
        if (!map.containsKey(key)) return null;
        Object value = map.get(key);
        if (value == null) return null;
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Invalid hardware property value type");
        }
        return text;
    }

    private static String parseSerialOrNull(NanoRegistryPropertyCodec.PropertyValue value) {
        if (value.stringValue != null) {
            try { return validateSerial(value.stringValue); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        if (value.dataValue != null && value.dataValue.length > 0 && value.dataValue.length <= MAX_SERIAL_LENGTH) {
            for (byte b : value.dataValue) {
                int unsigned = b & 0xFF;
                if (unsigned < 0x20 || unsigned > 0x7E) return null;
            }
            try { return validateSerial(new String(value.dataValue, StandardCharsets.US_ASCII)); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        return null;
    }

    private static String parseMacOrNull(NanoRegistryPropertyCodec.PropertyValue value) {
        if (value.stringValue != null) {
            try { return normalizeMac(value.stringValue); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        if (value.dataValue != null) {
            if (value.dataValue.length == 6) {
                return formatMacBytes(value.dataValue);
            }
            if (value.dataValue.length == 17) {
                for (byte b : value.dataValue) {
                    int unsigned = b & 0xFF;
                    if (unsigned < 0x20 || unsigned > 0x7E) return null;
                }
                try { return normalizeMac(new String(value.dataValue, StandardCharsets.US_ASCII)); }
                catch (IllegalArgumentException ignored) { return null; }
            }
        }
        return null;
    }

    private static String parseUdidOrNull(NanoRegistryPropertyCodec.PropertyValue value) {
        if (value.stringValue != null) {
            try { return validateUdid(value.stringValue); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        if (value.dataValue != null && (value.dataValue.length == 25 || value.dataValue.length == 40)) {
            for (byte b : value.dataValue) {
                int unsigned = b & 0xFF;
                if (unsigned < 0x20 || unsigned > 0x7E) return null;
            }
            try { return validateUdid(new String(value.dataValue, StandardCharsets.US_ASCII)); }
            catch (IllegalArgumentException ignored) { return null; }
        }
        return null;
    }

    static String validateUdid(String raw) {
        if (raw == null) throw new IllegalArgumentException("Invalid UDID");
        String trimmed = raw.trim();
        if (trimmed.length() == 40) {
            for (int i = 0; i < 40; i++) {
                if (!isHexChar(trimmed.charAt(i))) {
                    throw new IllegalArgumentException("Invalid 40-hex UDID");
                }
            }
            return trimmed;
        }
        if (trimmed.length() == 25 && trimmed.charAt(8) == '-') {
            for (int i = 0; i < 25; i++) {
                if (i == 8) continue;
                if (!isHexChar(trimmed.charAt(i))) {
                    throw new IllegalArgumentException("Invalid 8-16 hex UDID");
                }
            }
            return trimmed;
        }
        throw new IllegalArgumentException("Invalid UDID format");
    }

    private static boolean isHexChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    static String validateSerial(String raw) {
        if (raw == null) throw new IllegalArgumentException("Invalid serial number");
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_SERIAL_LENGTH) {
            throw new IllegalArgumentException("Invalid serial number");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                throw new IllegalArgumentException("Non-ASCII serial number");
            }
        }
        return trimmed;
    }

    static String normalizeMac(String raw) {
        if (raw == null || raw.length() != 17) {
            throw new IllegalArgumentException("Invalid MAC address");
        }
        char sep = raw.charAt(2);
        if (sep != ':' && sep != '-') {
            throw new IllegalArgumentException("Invalid MAC separator");
        }
        StringBuilder out = new StringBuilder(17);
        for (int i = 0; i < 17; i++) {
            char c = raw.charAt(i);
            if (i % 3 == 2) {
                if (c != sep) throw new IllegalArgumentException("Inconsistent MAC separator");
                out.append(':');
            } else {
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                    throw new IllegalArgumentException("Invalid MAC hex character");
                }
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    static String formatMacBytes(byte[] bytes) {
        if (bytes == null || bytes.length != 6) {
            throw new IllegalArgumentException("Invalid MAC byte length");
        }
        return String.format(Locale.US, "%02x:%02x:%02x:%02x:%02x:%02x",
                bytes[0] & 0xFF, bytes[1] & 0xFF, bytes[2] & 0xFF,
                bytes[3] & 0xFF, bytes[4] & 0xFF, bytes[5] & 0xFF);
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else out.append(c);
        }
        out.append('"');
    }
}
