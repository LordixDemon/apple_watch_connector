package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Sanitized, strictly zero-PII JSON status codec for Companion Apple Account authentication
 * shared across Java ({@code :core}, {@code :app}, {@code linux-watch-host}), Android Kotlin,
 * Desktop Rust, and Flutter.
 *
 * <p>Never carries email, DSID, altDSID, password, 2FA code, raw tokens, or full Companion
 * Anisette URL. Strictly Android API 33 compatible.</p>
 */
final class AppleAccountAuthStatusCodec {
    static final String BRIDGE_PREFIX = "BRIDGE_APPLE_ACCOUNT_V1:";
    static final String DESKTOP_PREFIX = "DESKTOP_APPLE_ACCOUNT_V1:";
    static final int VERSION = 1;
    static final int MAX_JSON_BYTES = 8 * 1024;
    static final int MAX_TRUSTED_PHONES = 16;
    static final int MAX_SERVICE_TOKEN_NAMES = 64;
    static final int MAX_ERROR_CODE_LEN = 48;
    private static final int MAX_PHONE_NUMBER_LEN = 64;
    private static final int MAX_PUSH_MODE_LEN = 32;

    static final String ANISETTE_MODE_WATCH_DIRECT = "watch_direct";
    static final String ANISETTE_MODE_COMPANION_PROXIED = "companion_proxied";

    private static final Set<String> SNAPSHOT_KEYS = Set.of(
            "version",
            "revision",
            "updatedAtMs",
            "phase",
            "signedIn",
            "authType",
            "anisetteMode",
            "companionAnisetteConfigured",
            "hasPet",
            "hasPlt",
            "hasIdmsData",
            "hasPassbookAuth",
            "serviceTokenNames",
            "trustedDeviceChallengeSent",
            "trustedPhones",
            "errorCode",
            "serverErrorCode");

    private static final Set<String> TRUSTED_PHONE_KEYS = Set.of(
            "id",
            "obfuscatedNumber",
            "pushMode");

    private AppleAccountAuthStatusCodec() {
    }

    enum AuthPhase {
        IDLE,
        SIGNING_IN,
        AWAITING_TWO_FACTOR,
        VERIFYING_TWO_FACTOR,
        SIGNED_IN,
        ERROR
    }

    record TrustedPhoneSummary(int id, String obfuscatedNumber, String pushMode) {
        TrustedPhoneSummary {
            if (id < 0) {
                throw new IllegalArgumentException("Invalid trusted phone id");
            }
            if (obfuscatedNumber == null || obfuscatedNumber.isEmpty()
                    || obfuscatedNumber.length() > MAX_PHONE_NUMBER_LEN) {
                throw new IllegalArgumentException("Invalid trusted phone obfuscatedNumber");
            }
            BridgeCodecSupport.rejectIsoControl(obfuscatedNumber, "obfuscatedNumber");
            if (pushMode != null) {
                if (pushMode.isEmpty() || pushMode.length() > MAX_PUSH_MODE_LEN) {
                    throw new IllegalArgumentException("Invalid trusted phone pushMode");
                }
                BridgeCodecSupport.rejectIsoControl(pushMode, "pushMode");
            }
        }
    }

    record Snapshot(
            int version,
            long revision,
            long updatedAtMs,
            AuthPhase phase,
            boolean signedIn,
            String authType,
            String anisetteMode,
            boolean companionAnisetteConfigured,
            boolean hasPet,
            boolean hasPlt,
            boolean hasIdmsData,
            boolean hasPassbookAuth,
            List<String> serviceTokenNames,
            boolean trustedDeviceChallengeSent,
            List<TrustedPhoneSummary> trustedPhones,
            String errorCode,
            Long serverErrorCode) {

        Snapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported Apple account status snapshot version");
            }
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid Apple account status revision");
            }
            if (updatedAtMs < 0L || updatedAtMs > BridgeCodecSupport.MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid Apple account status timestamp");
            }
            Objects.requireNonNull(phase, "Missing Apple account auth phase");
            authType = normalizeAuthType(authType);
            anisetteMode = normalizeAnisetteMode(anisetteMode);

            if (serviceTokenNames == null) {
                serviceTokenNames = List.of();
            } else {
                if (serviceTokenNames.size() > MAX_SERVICE_TOKEN_NAMES) {
                    throw new IllegalArgumentException("Too many Apple account serviceTokenNames");
                }
                List<String> validated = new ArrayList<>(serviceTokenNames.size());
                for (String name : serviceTokenNames) {
                    if (name == null || name.isEmpty()
                            || name.length() > AppleAccountVaultCodec.MAX_TOKEN_NAME_LEN) {
                        throw new IllegalArgumentException("Invalid Apple account service token name");
                    }
                    BridgeCodecSupport.rejectIsoControl(name, "serviceTokenNames");
                    validated.add(name);
                }
                serviceTokenNames = List.copyOf(validated);
            }

            if (trustedPhones == null) {
                trustedPhones = List.of();
            } else {
                if (trustedPhones.size() > MAX_TRUSTED_PHONES) {
                    throw new IllegalArgumentException("Too many trusted phones");
                }
                for (TrustedPhoneSummary phone : trustedPhones) {
                    if (phone == null) {
                        throw new IllegalArgumentException("Null trusted phone summary");
                    }
                }
                trustedPhones = List.copyOf(trustedPhones);
            }

            if (errorCode != null && !isValidErrorCode(errorCode)) {
                throw new IllegalArgumentException("Invalid Apple account status errorCode");
            }
            if (serverErrorCode != null) {
                long clamped = Math.max(
                        -BridgeCodecSupport.MAX_SAFE_JSON_INT,
                        Math.min(serverErrorCode.longValue(), BridgeCodecSupport.MAX_SAFE_JSON_INT));
                serverErrorCode = Long.valueOf(clamped);
            }
        }
    }

    static Snapshot initialIdle() {
        return new Snapshot(
                VERSION,
                0L,
                0L,
                AuthPhase.IDLE,
                false,
                null,
                null,
                false,
                false,
                false,
                false,
                false,
                List.of(),
                false,
                List.of(),
                null,
                null);
    }

    static String normalizeAnisetteMode(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (ANISETTE_MODE_WATCH_DIRECT.equals(lower)) {
            return ANISETTE_MODE_WATCH_DIRECT;
        }
        if (ANISETTE_MODE_COMPANION_PROXIED.equals(lower)) {
            return ANISETTE_MODE_COMPANION_PROXIED;
        }
        throw new IllegalArgumentException("Unsupported Anisette mode");
    }

    static String normalizeAnisetteModeOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (ANISETTE_MODE_WATCH_DIRECT.equals(lower)) {
            return ANISETTE_MODE_WATCH_DIRECT;
        }
        if (ANISETTE_MODE_COMPANION_PROXIED.equals(lower)) {
            return ANISETTE_MODE_COMPANION_PROXIED;
        }
        return null;
    }

    static String normalizeAuthType(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 64 || BridgeCodecSupport.hasControlChar(trimmed)) {
            throw new IllegalArgumentException("Invalid Apple account authType");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "hsa2", "hsa1", "sa", "managed", "unknown" -> lower;
            default -> "unknown";
        };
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

    static String encodeJson(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Missing Apple account status snapshot");
        }
        StringBuilder out = new StringBuilder(512);
        out.append("{\"version\":").append(snapshot.version());
        out.append(",\"revision\":").append(snapshot.revision());
        out.append(",\"updatedAtMs\":").append(snapshot.updatedAtMs());
        out.append(",\"phase\":");
        BridgeCodecSupport.appendJsonString(out, snapshot.phase().name());
        out.append(",\"signedIn\":").append(snapshot.signedIn());
        out.append(",\"authType\":");
        if (snapshot.authType() != null) {
            BridgeCodecSupport.appendJsonString(out, snapshot.authType());
        } else {
            out.append("null");
        }
        out.append(",\"anisetteMode\":");
        if (snapshot.anisetteMode() != null) {
            BridgeCodecSupport.appendJsonString(out, snapshot.anisetteMode());
        } else {
            out.append("null");
        }
        out.append(",\"companionAnisetteConfigured\":").append(snapshot.companionAnisetteConfigured());
        out.append(",\"hasPet\":").append(snapshot.hasPet());
        out.append(",\"hasPlt\":").append(snapshot.hasPlt());
        out.append(",\"hasIdmsData\":").append(snapshot.hasIdmsData());
        out.append(",\"hasPassbookAuth\":").append(snapshot.hasPassbookAuth());
        out.append(",\"serviceTokenNames\":[");
        List<String> names = snapshot.serviceTokenNames();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            BridgeCodecSupport.appendJsonString(out, names.get(i));
        }
        out.append("],\"trustedDeviceChallengeSent\":").append(snapshot.trustedDeviceChallengeSent());
        out.append(",\"trustedPhones\":[");
        List<TrustedPhoneSummary> phones = snapshot.trustedPhones();
        for (int i = 0; i < phones.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            TrustedPhoneSummary phone = phones.get(i);
            out.append("{\"id\":").append(phone.id());
            out.append(",\"obfuscatedNumber\":");
            BridgeCodecSupport.appendJsonString(out, phone.obfuscatedNumber());
            out.append(",\"pushMode\":");
            if (phone.pushMode() != null) {
                BridgeCodecSupport.appendJsonString(out, phone.pushMode());
            } else {
                out.append("null");
            }
            out.append('}');
        }
        out.append("],\"errorCode\":");
        if (snapshot.errorCode() != null) {
            BridgeCodecSupport.appendJsonString(out, snapshot.errorCode());
        } else {
            out.append("null");
        }
        out.append(",\"serverErrorCode\":");
        if (snapshot.serverErrorCode() != null) {
            out.append(snapshot.serverErrorCode().longValue());
        } else {
            out.append("null");
        }
        out.append('}');
        String json = out.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            throw new IllegalArgumentException("Apple account status JSON exceeds maximum size");
        }
        return json;
    }

    static byte[] encodeUtf8(Snapshot snapshot) {
        byte[] utf8 = encodeJson(snapshot).getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("Apple account status JSON exceeds maximum size");
        }
        return utf8;
    }

    static Snapshot decodeJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty Apple account status JSON");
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
            throw new IllegalArgumentException("Invalid Apple account status JSON length");
        }
        Object raw = BoundedJson.decode(utf8, MAX_JSON_BYTES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(raw, "Apple account status snapshot");
        BridgeCodecSupport.requireAllowedKeys(root, SNAPSHOT_KEYS, "Apple account status snapshot");

        int version = BridgeCodecSupport.requireInt(root, "version");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long updatedAtMs = BridgeCodecSupport.requireLong(root, "updatedAtMs");
        String phaseText = BridgeCodecSupport.requireString(root, "phase");
        AuthPhase phase;
        try {
            phase = AuthPhase.valueOf(phaseText);
        } catch (IllegalArgumentException badPhase) {
            throw new IllegalArgumentException("Invalid Apple account auth phase", badPhase);
        }
        boolean signedIn = BridgeCodecSupport.requireBoolean(root, "signedIn");
        String authType = BridgeCodecSupport.optionalString(root, "authType");
        String anisetteMode = BridgeCodecSupport.optionalString(root, "anisetteMode");
        boolean companionAnisetteConfigured = BridgeCodecSupport.requireBoolean(root, "companionAnisetteConfigured");
        boolean hasPet = BridgeCodecSupport.requireBoolean(root, "hasPet");
        boolean hasPlt = BridgeCodecSupport.requireBoolean(root, "hasPlt");
        boolean hasIdmsData = BridgeCodecSupport.requireBoolean(root, "hasIdmsData");
        boolean hasPassbookAuth = BridgeCodecSupport.requireBoolean(root, "hasPassbookAuth");

        Object namesRaw = root.get("serviceTokenNames");
        if (!(namesRaw instanceof List<?> nameList) || nameList.size() > MAX_SERVICE_TOKEN_NAMES) {
            throw new IllegalArgumentException("Invalid serviceTokenNames list");
        }
        List<String> serviceTokenNames = new ArrayList<>(nameList.size());
        for (Object item : nameList) {
            if (!(item instanceof String s) || s.isEmpty()) {
                throw new IllegalArgumentException("Invalid serviceTokenNames element");
            }
            BridgeCodecSupport.rejectIsoControl(s, "serviceTokenNames");
            serviceTokenNames.add(s);
        }

        boolean trustedDeviceChallengeSent = BridgeCodecSupport.requireBoolean(root, "trustedDeviceChallengeSent");
        Object phonesRaw = root.get("trustedPhones");
        if (!(phonesRaw instanceof List<?> phoneList) || phoneList.size() > MAX_TRUSTED_PHONES) {
            throw new IllegalArgumentException("Invalid trustedPhones list");
        }
        List<TrustedPhoneSummary> trustedPhones = new ArrayList<>(phoneList.size());
        for (Object item : phoneList) {
            Map<?, ?> phoneMap = BridgeCodecSupport.requireObject(item, "trustedPhone");
            BridgeCodecSupport.requireAllowedKeys(phoneMap, TRUSTED_PHONE_KEYS, "trustedPhone");
            trustedPhones.add(new TrustedPhoneSummary(
                    BridgeCodecSupport.requireInt(phoneMap, "id"),
                    BridgeCodecSupport.requireStrictString(phoneMap, "obfuscatedNumber"),
                    BridgeCodecSupport.optionalString(phoneMap, "pushMode")));
        }

        String errorCode = BridgeCodecSupport.optionalString(root, "errorCode");
        Long serverErrorCode = BridgeCodecSupport.optionalLong(root, "serverErrorCode");

        return new Snapshot(
                version,
                revision,
                updatedAtMs,
                phase,
                signedIn,
                authType,
                anisetteMode,
                companionAnisetteConfigured,
                hasPet,
                hasPlt,
                hasIdmsData,
                hasPassbookAuth,
                serviceTokenNames,
                trustedDeviceChallengeSent,
                trustedPhones,
                errorCode,
                serverErrorCode);
    }
}
