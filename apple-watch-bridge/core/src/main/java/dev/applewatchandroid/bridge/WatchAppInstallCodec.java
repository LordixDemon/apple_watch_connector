package dev.applewatchandroid.bridge;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded JSON/IPC codec, command parser, and CMS {@code .mobileprovision} metadata extractor
 * for Phase M4 WatchKit App Installer ({@code BRIDGE_APP_INSTALL_V1:} / {@code DESKTOP_APP_INSTALL_V1:})
 * and Provisioning Profiles ({@code BRIDGE_PROFILES_V1:} / {@code DESKTOP_PROFILES_V1:}).
 */
final class WatchAppInstallCodec {
    static final String BRIDGE_INSTALL_PREFIX = "BRIDGE_APP_INSTALL_V1:";
    static final String DESKTOP_INSTALL_PREFIX = "DESKTOP_APP_INSTALL_V1:";
    static final String BRIDGE_PROFILES_PREFIX = "BRIDGE_PROFILES_V1:";
    static final String DESKTOP_PROFILES_PREFIX = "DESKTOP_PROFILES_V1:";

    static final int VERSION = 1;
    static final int MAX_INSTALL_JSON_BYTES = 16 * 1024;
    static final int MAX_PROFILES_JSON_BYTES = 128 * 1024;
    static final int MAX_JSON_NODES = 16_384;
    static final int MAX_PROFILES = 128;
    static final long MAX_SAFE_JSON_INT = 9_007_199_254_740_992L;
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;

    static final String COMMAND_INSTALL_APP_PREFIX = "INSTALL_WATCH_APP_FILE:";
    static final String COMMAND_CANCEL_INSTALL = "CANCEL_WATCH_APP_INSTALL";
    static final String COMMAND_REQUEST_PROFILES = "REQUEST_WATCH_PROFILES";
    static final String COMMAND_INSTALL_PROFILE_PREFIX = "INSTALL_WATCH_PROFILE_FILE:";
    static final String COMMAND_REMOVE_PROFILE_PREFIX = "REMOVE_WATCH_PROFILE:";

    private static final int MAX_NAME_CHARS = 160;
    private static final int MAX_VERSION_CHARS = 64;
    private static final int MAX_ERROR_DOMAIN_CHARS = 128;
    private static final int MAX_ERROR_MESSAGE_CHARS = 512;

    private static final Set<String> INSTALL_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAt",
            "installId",
            "bundleId",
            "displayName",
            "shortVersion",
            "state",
            "progress",
            "bytesSent",
            "totalBytes",
            "profileUdidStatus",
            "errorCode",
            "errorDomain",
            "misErrorCode",
            "errorMessage");

    private static final Set<String> PROFILES_ROOT_KEYS = Set.of(
            "version",
            "pair",
            "epoch",
            "revision",
            "observedAt",
            "canManage",
            "profiles",
            "lastError");

    private static final Set<String> PROFILE_ENTRY_KEYS = Set.of(
            "uuid",
            "name",
            "teamName",
            "teamId",
            "appId",
            "expirationEpochMs",
            "expired",
            "provisionsAllDevices");

    private static final Set<String> PROFILES_ERROR_KEYS = Set.of(
            "action",
            "code",
            "misErrorCode");

    enum State {
        OPENING_CHANNEL,
        STAGE1_PLACEHOLDER,
        STAGE2_TRANSFERRING,
        STAGE2_INSTALLING,
        CANCELLING,
        COMPLETED,
        FAILED,
        CANCELLED;

        boolean isTerminal() {
            return this == COMPLETED || this == FAILED || this == CANCELLED;
        }
    }

    record StagedFileCommand(String tokenUuid, String sha256Hex) {
        StagedFileCommand {
            if (!isLowercaseCanonicalUuid(tokenUuid)) {
                throw new IllegalArgumentException("Invalid staged token UUID");
            }
            if (!isLowercaseSha256Hex(sha256Hex)) {
                throw new IllegalArgumentException("Invalid staged SHA-256 hex");
            }
        }

        @Override
        public String toString() {
            return "StagedFileCommand[redacted]";
        }
    }

    record InstallSnapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            String installId,
            String bundleId,
            String displayName,
            String shortVersion,
            State state,
            double progress,
            long bytesSent,
            long totalBytes,
            WatchAppPackageValidator.ProfileUdidStatus profileUdidStatus,
            Long errorCode,
            String errorDomain,
            Long misErrorCode,
            String errorMessage) {
        InstallSnapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported app install snapshot version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT
                    || observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid revision or observedAt");
            }
            if (!isCanonicalUuid(installId)) {
                throw new IllegalArgumentException("Invalid installId");
            }
            if (bundleId != null && !AppSyncConduitCodec.validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid bundleId");
            }
            displayName = AppSyncConduitCodec.sanitizeOptional(displayName, MAX_NAME_CHARS);
            shortVersion = AppSyncConduitCodec.sanitizeOptional(shortVersion, MAX_VERSION_CHARS);
            Objects.requireNonNull(state, "Missing install state");
            if (!Double.isFinite(progress) || progress < 0.0 || progress > 1.0) {
                throw new IllegalArgumentException("Invalid progress value");
            }
            if (bytesSent < 0L || bytesSent > MAX_SAFE_JSON_INT
                    || totalBytes < 0L || totalBytes > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid transfer byte counts");
            }
            Objects.requireNonNull(profileUdidStatus, "Missing profileUdidStatus");
            if (errorCode != null && (errorCode < -MAX_SAFE_JSON_INT || errorCode > MAX_SAFE_JSON_INT)) {
                throw new IllegalArgumentException("errorCode out of safe JSON integer range");
            }
            if (misErrorCode != null && (misErrorCode < Integer.MIN_VALUE || misErrorCode > Integer.MAX_VALUE)) {
                throw new IllegalArgumentException("misErrorCode out of int32 range");
            }
            errorDomain = AppSyncConduitCodec.sanitizeOptional(errorDomain, MAX_ERROR_DOMAIN_CHARS);
            errorMessage = AppSyncConduitCodec.sanitizeOptional(errorMessage, MAX_ERROR_MESSAGE_CHARS);
        }

        @Override
        public String toString() {
            return "InstallSnapshot[state=" + state + ", rev=" + revision + ", progress=" + progress + "]";
        }
    }

    record ProvisioningProfileSummary(
            String uuid,
            String name,
            String teamName,
            String teamId,
            String appId,
            long expirationEpochMs,
            boolean expired,
            boolean provisionsAllDevices) {
        ProvisioningProfileSummary {
            if (!AppSyncConduitCodec.validProfileUuid(uuid)) {
                throw new IllegalArgumentException("Invalid provisioning profile UUID");
            }
            String cleanName = AppSyncConduitCodec.sanitizeOptional(name, MAX_NAME_CHARS);
            name = cleanName != null ? cleanName : uuid;
            teamName = AppSyncConduitCodec.sanitizeOptional(teamName, MAX_NAME_CHARS);
            teamId = AppSyncConduitCodec.sanitizeOptional(teamId, MAX_VERSION_CHARS);
            appId = AppSyncConduitCodec.sanitizeOptional(appId, 255);
            if (expirationEpochMs < 0L || expirationEpochMs > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid expirationEpochMs");
            }
        }

        @Override
        public String toString() {
            return "ProvisioningProfileSummary[expired=" + expired + ", enterprise=" + provisionsAllDevices + "]";
        }
    }

    record ProfilesError(String action, long code, Long misErrorCode) {
        ProfilesError {
            if (!"fetch".equals(action) && !"install".equals(action) && !"remove".equals(action)) {
                throw new IllegalArgumentException("Invalid profile error action");
            }
            if (code < -MAX_SAFE_JSON_INT || code > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Profile error code out of range");
            }
            if (misErrorCode != null && (misErrorCode < Integer.MIN_VALUE || misErrorCode > Integer.MAX_VALUE)) {
                throw new IllegalArgumentException("Profile misErrorCode out of int32 range");
            }
        }

        @Override
        public String toString() {
            return "ProfilesError[action=" + action + ", code=" + code + "]";
        }
    }

    record ProfilesSnapshot(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            boolean canManage,
            List<ProvisioningProfileSummary> profiles,
            ProfilesError lastError) {
        ProfilesSnapshot {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported profiles snapshot version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT
                    || observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid profiles revision or observedAt");
            }
            Objects.requireNonNull(profiles, "Missing profiles list");
            if (profiles.size() > MAX_PROFILES) {
                throw new IllegalArgumentException("Profiles list exceeds bound");
            }
            profiles = List.copyOf(profiles);
        }

        @Override
        public String toString() {
            return "ProfilesSnapshot[rev=" + revision + ", count=" + profiles.size() + "]";
        }
    }

    record ProfileInspection(
            ProvisioningProfileSummary summary,
            WatchAppPackageValidator.ProfileUdidStatus udidStatus) {
        ProfileInspection {
            Objects.requireNonNull(summary, "Missing profile summary");
            Objects.requireNonNull(udidStatus, "Missing profile UDID status");
        }

        @Override
        public String toString() {
            return "ProfileInspection[udidStatus=" + udidStatus + ", expired=" + summary.expired() + "]";
        }
    }

    private WatchAppInstallCodec() {
    }

    // -------------------------------------------------------------------------
    // Command validation & formatting
    // -------------------------------------------------------------------------

    static boolean isCommand(String line) {
        return isAppInstallCommand(line) || isProfileCommand(line);
    }

    static boolean isAppInstallCommand(String line) {
        if (line == null) {
            return false;
        }
        if (COMMAND_CANCEL_INSTALL.equals(line)) {
            return true;
        }
        if (line.startsWith(COMMAND_INSTALL_APP_PREFIX)) {
            try {
                parseInstallAppCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return false;
    }

    static boolean isProfileCommand(String line) {
        if (line == null) {
            return false;
        }
        if (COMMAND_REQUEST_PROFILES.equals(line)) {
            return true;
        }
        if (line.startsWith(COMMAND_INSTALL_PROFILE_PREFIX)) {
            try {
                parseInstallProfileCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        if (line.startsWith(COMMAND_REMOVE_PROFILE_PREFIX)) {
            try {
                parseRemoveProfileCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return false;
    }

    static String installAppCommand(String tokenUuid, String sha256Hex) {
        StagedFileCommand checked = new StagedFileCommand(tokenUuid, sha256Hex);
        return COMMAND_INSTALL_APP_PREFIX + checked.tokenUuid() + ":" + checked.sha256Hex();
    }

    static String installProfileCommand(String tokenUuid, String sha256Hex) {
        StagedFileCommand checked = new StagedFileCommand(tokenUuid, sha256Hex);
        return COMMAND_INSTALL_PROFILE_PREFIX + checked.tokenUuid() + ":" + checked.sha256Hex();
    }

    static String removeProfileCommand(String profileUuid) {
        if (!AppSyncConduitCodec.validProfileUuid(profileUuid)) {
            throw new IllegalArgumentException("Invalid profile UUID");
        }
        return COMMAND_REMOVE_PROFILE_PREFIX + profileUuid;
    }

    static StagedFileCommand parseInstallAppCommand(String line) {
        return parseStagedFileCommand(line, COMMAND_INSTALL_APP_PREFIX);
    }

    static StagedFileCommand parseInstallProfileCommand(String line) {
        return parseStagedFileCommand(line, COMMAND_INSTALL_PROFILE_PREFIX);
    }

    static String parseRemoveProfileCommand(String line) {
        if (line == null || !line.startsWith(COMMAND_REMOVE_PROFILE_PREFIX)) {
            throw new IllegalArgumentException("Not a remove profile command");
        }
        String uuid = line.substring(COMMAND_REMOVE_PROFILE_PREFIX.length());
        if (!AppSyncConduitCodec.validProfileUuid(uuid)) {
            throw new IllegalArgumentException("Invalid remove profile UUID");
        }
        return uuid;
    }

    private static StagedFileCommand parseStagedFileCommand(String line, String prefix) {
        if (line == null || !line.startsWith(prefix)) {
            throw new IllegalArgumentException("Missing staged file command prefix");
        }
        String rest = line.substring(prefix.length());
        int colon = rest.indexOf(':');
        if (colon != 36 || rest.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("Malformed staged file command");
        }
        return new StagedFileCommand(rest.substring(0, colon), rest.substring(colon + 1));
    }

    static boolean isLowercaseCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean isCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean isLowercaseSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // InstallSnapshot JSON codec (<= 16 KiB)
    // -------------------------------------------------------------------------

    static String encodeInstallJson(InstallSnapshot snap) {
        Objects.requireNonNull(snap, "Missing install snapshot");
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(snap.version());
        sb.append(",\"pair\":");
        appendJsonString(sb, snap.pair().toString());
        sb.append(",\"epoch\":");
        appendJsonString(sb, snap.epoch().toString());
        sb.append(",\"revision\":").append(snap.revision());
        sb.append(",\"observedAt\":").append(snap.observedAt());
        sb.append(",\"installId\":");
        appendJsonString(sb, snap.installId());
        if (snap.bundleId() != null) {
            sb.append(",\"bundleId\":");
            appendJsonString(sb, snap.bundleId());
        }
        if (snap.displayName() != null) {
            sb.append(",\"displayName\":");
            appendJsonString(sb, snap.displayName());
        }
        if (snap.shortVersion() != null) {
            sb.append(",\"shortVersion\":");
            appendJsonString(sb, snap.shortVersion());
        }
        sb.append(",\"state\":");
        appendJsonString(sb, snap.state().name());
        sb.append(",\"progress\":").append(formatProgress(snap.progress()));
        sb.append(",\"bytesSent\":").append(snap.bytesSent());
        sb.append(",\"totalBytes\":").append(snap.totalBytes());
        sb.append(",\"profileUdidStatus\":");
        appendJsonString(sb, snap.profileUdidStatus().name());
        if (snap.errorCode() != null) {
            sb.append(",\"errorCode\":").append(snap.errorCode());
        }
        if (snap.errorDomain() != null) {
            sb.append(",\"errorDomain\":");
            appendJsonString(sb, snap.errorDomain());
        }
        if (snap.misErrorCode() != null) {
            sb.append(",\"misErrorCode\":").append(snap.misErrorCode());
        }
        if (snap.errorMessage() != null) {
            sb.append(",\"errorMessage\":");
            appendJsonString(sb, snap.errorMessage());
        }
        sb.append('}');
        String encoded = sb.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_INSTALL_JSON_BYTES) {
            throw new IllegalArgumentException("Install snapshot JSON exceeds 16 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeInstallUtf8(InstallSnapshot snap) {
        return encodeInstallJson(snap).getBytes(StandardCharsets.UTF_8);
    }

    static InstallSnapshot decodeInstallJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty install snapshot JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeInstallUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static InstallSnapshot decodeInstallUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_INSTALL_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid install snapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(utf8, MAX_INSTALL_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Install snapshot root is not an object");
        }
        requireAllowedKeys(map, INSTALL_KEYS, "install snapshot");
        int version = (int) requireLong(map, "version");
        UUID pair = requireUuid(map, "pair");
        UUID epoch = requireUuid(map, "epoch");
        long revision = requireLong(map, "revision");
        long observedAt = requireLong(map, "observedAt");
        String installId = requireStrictString(map, "installId");
        String bundleId = optionalStrictString(map, "bundleId");
        String displayName = optionalStrictString(map, "displayName");
        String shortVersion = optionalStrictString(map, "shortVersion");
        State state = State.valueOf(requireStrictString(map, "state"));
        double progress = requireDouble(map, "progress");
        long bytesSent = requireLong(map, "bytesSent");
        long totalBytes = requireLong(map, "totalBytes");
        WatchAppPackageValidator.ProfileUdidStatus udidStatus =
                WatchAppPackageValidator.ProfileUdidStatus.valueOf(requireStrictString(map, "profileUdidStatus"));
        Long errorCode = optionalLong(map, "errorCode");
        String errorDomain = optionalStrictString(map, "errorDomain");
        Long misErrorCode = optionalLong(map, "misErrorCode");
        String errorMessage = optionalStrictString(map, "errorMessage");
        return new InstallSnapshot(
                version, pair, epoch, revision, observedAt,
                installId, bundleId, displayName, shortVersion,
                state, progress, bytesSent, totalBytes, udidStatus,
                errorCode, errorDomain, misErrorCode, errorMessage);
    }

    // -------------------------------------------------------------------------
    // ProfilesSnapshot JSON codec (<= 128 KiB)
    // -------------------------------------------------------------------------

    static String encodeProfilesJson(ProfilesSnapshot snap) {
        Objects.requireNonNull(snap, "Missing profiles snapshot");
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(snap.version());
        sb.append(",\"pair\":");
        appendJsonString(sb, snap.pair().toString());
        sb.append(",\"epoch\":");
        appendJsonString(sb, snap.epoch().toString());
        sb.append(",\"revision\":").append(snap.revision());
        sb.append(",\"observedAt\":").append(snap.observedAt());
        sb.append(",\"canManage\":").append(snap.canManage());
        sb.append(",\"profiles\":[");
        List<ProvisioningProfileSummary> list = snap.profiles();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            ProvisioningProfileSummary p = list.get(i);
            sb.append("{\"uuid\":");
            appendJsonString(sb, p.uuid());
            sb.append(",\"name\":");
            appendJsonString(sb, p.name());
            if (p.teamName() != null) {
                sb.append(",\"teamName\":");
                appendJsonString(sb, p.teamName());
            }
            if (p.teamId() != null) {
                sb.append(",\"teamId\":");
                appendJsonString(sb, p.teamId());
            }
            if (p.appId() != null) {
                sb.append(",\"appId\":");
                appendJsonString(sb, p.appId());
            }
            sb.append(",\"expirationEpochMs\":").append(p.expirationEpochMs());
            sb.append(",\"expired\":").append(p.expired());
            sb.append(",\"provisionsAllDevices\":").append(p.provisionsAllDevices());
            sb.append('}');
        }
        sb.append(']');
        if (snap.lastError() != null) {
            ProfilesError err = snap.lastError();
            sb.append(",\"lastError\":{\"action\":");
            appendJsonString(sb, err.action());
            sb.append(",\"code\":").append(err.code());
            if (err.misErrorCode() != null) {
                sb.append(",\"misErrorCode\":").append(err.misErrorCode());
            }
            sb.append('}');
        }
        sb.append('}');
        String encoded = sb.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_PROFILES_JSON_BYTES) {
            throw new IllegalArgumentException("Profiles snapshot JSON exceeds 128 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeProfilesUtf8(ProfilesSnapshot snap) {
        return encodeProfilesJson(snap).getBytes(StandardCharsets.UTF_8);
    }

    static ProfilesSnapshot decodeProfilesJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty profiles snapshot JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeProfilesUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static ProfilesSnapshot decodeProfilesUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_PROFILES_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid profiles snapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(utf8, MAX_PROFILES_JSON_BYTES, MAX_JSON_NODES);
        if (!(decoded instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Profiles snapshot root is not an object");
        }
        requireAllowedKeys(map, PROFILES_ROOT_KEYS, "profiles snapshot");
        int version = (int) requireLong(map, "version");
        UUID pair = requireUuid(map, "pair");
        UUID epoch = requireUuid(map, "epoch");
        long revision = requireLong(map, "revision");
        long observedAt = requireLong(map, "observedAt");
        boolean canManage = requireBoolean(map, "canManage");
        Object rawProfiles = map.get("profiles");
        if (!(rawProfiles instanceof List<?> items) || items.size() > MAX_PROFILES) {
            throw new IllegalArgumentException("Invalid profiles array");
        }
        List<ProvisioningProfileSummary> profiles = new ArrayList<>(items.size());
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> entry)) {
                throw new IllegalArgumentException("Profile entry is not an object");
            }
            requireAllowedKeys(entry, PROFILE_ENTRY_KEYS, "profile entry");
            profiles.add(new ProvisioningProfileSummary(
                    requireStrictString(entry, "uuid"),
                    requireStrictString(entry, "name"),
                    optionalStrictString(entry, "teamName"),
                    optionalStrictString(entry, "teamId"),
                    optionalStrictString(entry, "appId"),
                    requireLong(entry, "expirationEpochMs"),
                    requireBoolean(entry, "expired"),
                    requireBoolean(entry, "provisionsAllDevices")));
        }
        ProfilesError lastError = null;
        if (map.containsKey("lastError") && map.get("lastError") != null) {
            Object rawErr = map.get("lastError");
            if (!(rawErr instanceof Map<?, ?> errMap)) {
                throw new IllegalArgumentException("Invalid profiles lastError");
            }
            requireAllowedKeys(errMap, PROFILES_ERROR_KEYS, "profiles lastError");
            lastError = new ProfilesError(
                    requireStrictString(errMap, "action"),
                    requireLong(errMap, "code"),
                    optionalLong(errMap, "misErrorCode"));
        }
        return new ProfilesSnapshot(version, pair, epoch, revision, observedAt, canManage, profiles, lastError);
    }

    // -------------------------------------------------------------------------
    // .mobileprovision CMS XML metadata extractor (zero-DOM, wipes sensitive data)
    // -------------------------------------------------------------------------

    static ProfileInspection inspectMobileProvision(
            byte[] cmsBytes,
            String observedWatchUdid,
            long nowMs) {
        if (cmsBytes == null || cmsBytes.length == 0
                || cmsBytes.length > WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES) {
            throw new IllegalArgumentException("Provisioning profile size out of bounds");
        }
        byte[] plistSlice = extractCmsXmlPlistSlice(cmsBytes);
        Object decoded = null;
        try {
            decoded = WatchAppPackageValidator.parseXmlPlist(plistSlice, WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES);
            if (!(decoded instanceof Map<?, ?> dict)) {
                throw new IllegalArgumentException("Provisioning profile plist root is not a dictionary");
            }
            return inspectProfileDict(null, dict, observedWatchUdid, nowMs);
        } catch (IOException malformed) {
            throw new IllegalArgumentException("Malformed provisioning profile XML plist", malformed);
        } finally {
            Arrays.fill(plistSlice, (byte) 0);
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static ProvisioningProfileSummary extractProfileSummary(
            String fallbackKey,
            Object rawEntry,
            long nowMs) {
        if (rawEntry instanceof byte[] rawBytes) {
            if (rawBytes.length == 0 || rawBytes.length > WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES) {
                return null;
            }
            byte[] slice = null;
            Object decoded = null;
            try {
                if (rawBytes.length >= 8 && rawBytes[0] == 'b' && rawBytes[1] == 'p' && rawBytes[2] == 'l'
                        && rawBytes[3] == 'i' && rawBytes[4] == 's' && rawBytes[5] == 't') {
                    decoded = AppleBinaryPropertyList.decodeBounded(
                            rawBytes, WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES, 4096);
                } else {
                    slice = extractCmsXmlPlistSlice(rawBytes);
                    decoded = WatchAppPackageValidator.parseXmlPlist(
                            slice, WatchAppPackageValidator.MAX_EMBEDDED_PROFILE_BYTES);
                }
                if (!(decoded instanceof Map<?, ?> dict)) {
                    return null;
                }
                return inspectProfileDict(fallbackKey, dict, null, nowMs).summary();
            } catch (IOException | IllegalArgumentException malformed) {
                return null;
            } finally {
                if (slice != null) {
                    Arrays.fill(slice, (byte) 0);
                }
                IdsMessageProtectionIdentity.wipeValues(decoded);
            }
        }
        if (rawEntry instanceof Map<?, ?> dict) {
            try {
                return inspectProfileDict(fallbackKey, dict, null, nowMs).summary();
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        return null;
    }

    private static ProfileInspection inspectProfileDict(
            String fallbackKey,
            Map<?, ?> dict,
            String observedWatchUdid,
            long nowMs) {
        String uuid = dict.get("UUID") instanceof String s && AppSyncConduitCodec.validProfileUuid(s)
                ? s
                : (fallbackKey != null && AppSyncConduitCodec.validProfileUuid(fallbackKey) ? fallbackKey : null);
        if (uuid == null) {
            throw new IllegalArgumentException("Provisioning profile is missing UUID");
        }
        String name = dict.get("Name") instanceof String s ? s : uuid;
        String teamName = dict.get("TeamName") instanceof String s ? s : null;
        String teamId = null;
        Object rawTeamIds = dict.get("TeamIdentifier");
        if (rawTeamIds instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof String firstTeam) {
            teamId = firstTeam;
        } else if (rawTeamIds instanceof String singleTeam) {
            teamId = singleTeam;
        }
        String appId = null;
        if (dict.get("Entitlements") instanceof Map<?, ?> entitlements
                && entitlements.get("application-identifier") instanceof String entAppId) {
            appId = entAppId;
        }
        if (appId == null && dict.get("AppIDName") instanceof String appIdName) {
            appId = appIdName;
        }
        long expirationMs = parseExpirationEpochMs(dict.get("ExpirationDate"));
        boolean expired = expirationMs > 0L && expirationMs < nowMs;
        boolean enterprise = Boolean.TRUE.equals(dict.get("ProvisionsAllDevices"));

        WatchAppPackageValidator.ProfileUdidStatus udidStatus;
        if (enterprise) {
            udidStatus = WatchAppPackageValidator.ProfileUdidStatus.ENTERPRISE;
        } else if (observedWatchUdid == null || observedWatchUdid.isEmpty()) {
            udidStatus = WatchAppPackageValidator.ProfileUdidStatus.UNCHECKED;
        } else {
            Object rawDevices = dict.get("ProvisionedDevices");
            if (rawDevices instanceof List<?> devices) {
                boolean matched = false;
                for (Object item : devices) {
                    if (item instanceof String devUdid && devUdid.equalsIgnoreCase(observedWatchUdid)) {
                        matched = true;
                        break;
                    }
                }
                udidStatus = matched
                        ? WatchAppPackageValidator.ProfileUdidStatus.MATCHED
                        : WatchAppPackageValidator.ProfileUdidStatus.MISMATCH;
            } else {
                udidStatus = WatchAppPackageValidator.ProfileUdidStatus.MISMATCH;
            }
        }
        ProvisioningProfileSummary summary = new ProvisioningProfileSummary(
                uuid, name, teamName, teamId, appId, expirationMs, expired, enterprise);
        return new ProfileInspection(summary, udidStatus);
    }

    private static long parseExpirationEpochMs(Object rawDate) {
        if (rawDate instanceof AppleBinaryPropertyList.CocoaDate cocoaDate) {
            double unixSec = cocoaDate.secondsSince2001() + AppSyncConduitCodec.APPLE_EPOCH_OFFSET_SECONDS;
            if (!Double.isFinite(unixSec) || unixSec <= 0.0) {
                return 0L;
            }
            double ms = unixSec * 1000.0;
            if (ms >= (double) MAX_EPOCH_MS) {
                return MAX_EPOCH_MS;
            }
            return Math.max(0L, Math.min(Math.round(ms), MAX_EPOCH_MS));
        }
        if (rawDate instanceof String iso && !iso.isEmpty()) {
            try {
                long ms = Instant.parse(iso.trim()).toEpochMilli();
                return Math.max(0L, Math.min(ms, MAX_EPOCH_MS));
            } catch (DateTimeParseException | ArithmeticException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static byte[] extractCmsXmlPlistSlice(byte[] cmsBytes) {
        byte[] xmlMarker = "<?xml".getBytes(StandardCharsets.US_ASCII);
        byte[] plistStartMarker = "<plist".getBytes(StandardCharsets.US_ASCII);
        byte[] plistEndMarker = "</plist>".getBytes(StandardCharsets.US_ASCII);
        int start = indexOfBytes(cmsBytes, xmlMarker, 0);
        if (start < 0) {
            start = indexOfBytes(cmsBytes, plistStartMarker, 0);
        }
        if (start < 0) {
            throw new IllegalArgumentException("Provisioning profile contains no XML plist payload");
        }
        int end = indexOfBytes(cmsBytes, plistEndMarker, start);
        if (end < 0) {
            throw new IllegalArgumentException("Provisioning profile XML plist is truncated");
        }
        return Arrays.copyOfRange(cmsBytes, start, end + plistEndMarker.length);
    }

    private static int indexOfBytes(byte[] haystack, byte[] needle, int fromIndex) {
        int limit = haystack.length - needle.length;
        outer:
        for (int i = Math.max(0, fromIndex); i <= limit; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // JSON helpers
    // -------------------------------------------------------------------------

    private static void requireAllowedKeys(Map<?, ?> map, Set<String> allowed, String label) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw new IllegalArgumentException("Unexpected field in " + label);
            }
        }
    }

    private static UUID requireUuid(Map<?, ?> map, String key) {
        String text = requireStrictString(map, key);
        if (!isCanonicalUuid(text)) {
            throw new IllegalArgumentException("Invalid UUID for " + key);
        }
        return UUID.fromString(text);
    }

    private static String requireStrictString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text) || text.isEmpty()) {
            throw new IllegalArgumentException("Missing string field: " + key);
        }
        rejectControlChars(text, key);
        return text;
    }

    private static String optionalStrictString(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException("Invalid string field: " + key);
        }
        rejectControlChars(text, key);
        return text;
    }

    private static void rejectControlChars(String text, String key) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c)) {
                throw new IllegalArgumentException("Control character in field: " + key);
            }
        }
    }

    private static long requireLong(Map<?, ?> map, String key) {
        Long value = optionalLong(map, key);
        if (value == null) {
            throw new IllegalArgumentException("Missing integer field: " + key);
        }
        return value;
    }

    private static Long optionalLong(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        Object value = map.get(key);
        if (value instanceof Long l) {
            if (l < -MAX_SAFE_JSON_INT || l > MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Integer out of safe JSON range: " + key);
            }
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || Math.rint(d) != d
                    || d < -(double) MAX_SAFE_JSON_INT || d > (double) MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid integer field: " + key);
            }
            return d.longValue();
        }
        throw new IllegalArgumentException("Invalid integer field: " + key);
    }

    private static double requireDouble(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number num) {
            double d = num.doubleValue();
            if (Double.isFinite(d)) {
                return d;
            }
        }
        throw new IllegalArgumentException("Invalid numeric field: " + key);
    }

    private static boolean requireBoolean(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException("Missing boolean field: " + key);
        }
        return flag;
    }

    private static String formatProgress(double progress) {
        double clamped = Math.max(0.0, Math.min(1.0, progress));
        long roundedThousandths = Math.round(clamped * 1000.0);
        if (roundedThousandths == 0L) return "0.0";
        if (roundedThousandths == 1000L) return "1.0";
        return String.format(Locale.US, "%.3f", roundedThousandths / 1000.0);
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) {
                        out.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
