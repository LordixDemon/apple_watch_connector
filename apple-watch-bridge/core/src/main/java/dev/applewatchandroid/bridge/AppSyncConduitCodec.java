package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded wire codec for {@code com.apple.private.alloy.appsyncconduit.v2}
 * (Class C, IDS {@code COMMAND_DICTIONARY = 0x06}).
 *
 * <p>Covers Phase M1 reunion sync, app info hydration, available built-in system
 * apps, {@code IXAppRemovability} queries/updates, uninstall ({@code T=3}),
 * built-in system app reinstall ({@code T=21}), and empty companion catalog replies
 * when no counterpart catalog is active.</p>
 */
final class AppSyncConduitCodec {
    static final String TOPIC = IdsApplicationRoute.APP_SYNC_CONDUIT_SERVICE;
    static final String LEGACY_TOPIC = IdsApplicationRoute.APP_SYNC_CONDUIT_LEGACY_SERVICE;
    private static final int MAX_VERSION_SEGMENTS = 8;
    private static final int MAX_VERSION_SEGMENT_VALUE = 999_999;
    static final long APPLE_EPOCH_OFFSET_SECONDS = 978_307_200L;
    static final long DEFAULT_EXPIRY_TTL_SECONDS = 3600L;
    static final long DEFAULT_RPC_TTL_SECONDS = 120L;
    static final int MAX_INBOUND_BYTES = 2 * 1024 * 1024;
    static final int MAX_INBOUND_OBJECTS = 32_768;
    static final int FETCH_APP_INFO_BATCH_SIZE = 12;
    static final int MAX_LOCALIZED_NAMES = 8;
    static final int MAX_DISPLAY_NAME_CHARS = 160;
    static final int MAX_VERSION_CHARS = 64;
    static final int MAX_ERROR_DOMAIN_CHARS = 128;

    static final long TYPE_REUNION_SYNC = 1L;
    static final long TYPE_REUNION_SYNC_RESPONSE = 2L;
    static final long TYPE_UNINSTALL = 3L;
    static final long TYPE_INSTALL_UPDATE = 4L;
    static final long TYPE_UNINSTALL_RESPONSE = 5L;
    static final long TYPE_INSTALL_PROFILE = 6L;
    static final long TYPE_INSTALL_PROFILE_RESPONSE = 7L;
    static final long TYPE_FETCH_PROFILES = 8L;
    static final long TYPE_FETCH_PROFILES_RESPONSE = 9L;
    static final long TYPE_REMOVE_PROFILE = 12L;
    static final long TYPE_REMOVE_PROFILE_RESPONSE = 13L;
    static final int MAX_PROFILE_BYTES = 128 * 1024;
    static final long TYPE_INSTALL_SYSTEM_APP = 21L;
    static final long TYPE_INSTALL_SYSTEM_APP_RESPONSE = 22L;
    static final long TYPE_FETCH_APP_INFO = 23L;
    static final long TYPE_FETCH_APP_INFO_RESPONSE = 24L;
    static final long TYPE_FETCH_APP_EVENTS = 25L;
    static final long TYPE_FETCH_APP_EVENTS_RESPONSE = 26L;
    static final long TYPE_ACK_APP_EVENTS = 27L;
    static final long TYPE_FETCH_BUNDLE_IDS = 28L;
    static final long TYPE_FETCH_BUNDLE_IDS_RESPONSE = 29L;
    static final long TYPE_FETCH_AVAILABLE_SYSTEM_APPS = 30L;
    static final long TYPE_DEFAULT_APPS = TYPE_FETCH_AVAILABLE_SYSTEM_APPS;
    static final long TYPE_FETCH_AVAILABLE_SYSTEM_APPS_RESPONSE = 31L;
    static final long TYPE_INSTALL_FAILURE = 32L;
    static final long TYPE_REMOVABILITY_UPDATE = 33L;
    static final long TYPE_FETCH_REMOVABILITY = 34L;
    static final long TYPE_SYNC_FINISHED = TYPE_FETCH_REMOVABILITY;
    static final long TYPE_FETCH_REMOVABILITY_RESPONSE = 35L;

    /** {@code IXAppRemovability} enum verified in iOS 26.2 & watchOS 26.2 {@code InstallCoordination}. */
    static final int REMOVABILITY_UNKNOWN = 0;
    static final int REMOVABILITY_POSSIBLE_AND_ALLOWED = 1;
    static final int REMOVABILITY_POSSIBLE_BUT_DISALLOWED = 2;
    static final int REMOVABILITY_NOT_POSSIBLE = 3;

    static final int APP_TYPE_UNKNOWN = 0;
    static final int APP_TYPE_SYSTEM = 1;
    static final int APP_TYPE_USER = 2;

    static final int APP_MODE_UNKNOWN = 0;
    static final int APP_MODE_DEPENDENT = 1;
    static final int APP_MODE_INDEPENDENT = 2;
    static final int APP_MODE_WATCH_ONLY = 3;

    private static final Set<String> ALLOWED_LOCALES = Set.of(
            "", "en", "ru", "zh", "zh-Hans", "zh-Hant", "ko");

    /** Public built-in Apple Watch system bundle identifiers announced by iPhone. */
    static final List<String> DEFAULT_WATCH_APPS = List.of(
            "com.apple.NanoHome",
            "com.apple.NanoNotes",
            "com.apple.NanoBooks",
            "com.apple.NanoMail",
            "com.apple.VoiceMemos",
            "com.apple.podcasts",
            "com.apple.NanoMusic",
            "com.apple.NanoWorldClock",
            "com.apple.ActivityMonitorApp",
            "com.apple.weather.watchapp",
            "com.apple.NanoCamera",
            "com.apple.NanoCalendar",
            "com.apple.MobileSMS",
            "com.apple.NanoReminders",
            "com.apple.shortcuts.watch",
            "com.apple.AppStore",
            "com.apple.NanoPhotos",
            "com.apple.NanoPassbook",
            "com.apple.tincan",
            "com.apple.NanoCompass.watchkitapp",
            "com.apple.stocks.watchapp",
            "com.apple.NanoMaps",
            "com.apple.NanoCalculator.watchkitapp",
            "com.apple.nanonews",
            "com.apple.NanoContacts");

    record CompactAppRecord(
            String bundleId,
            String bundleVersion,
            String shortVersion,
            String companionBundleId,
            int appType,
            int appMode) {
        CompactAppRecord {
            if (!validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid compact bundle identifier");
            }
            bundleVersion = sanitizeOptional(bundleVersion, MAX_VERSION_CHARS);
            shortVersion = sanitizeOptional(shortVersion, MAX_VERSION_CHARS);
            companionBundleId = validBundleId(companionBundleId) ? companionBundleId : null;
            if (appType < APP_TYPE_UNKNOWN || appType > APP_TYPE_USER) {
                appType = APP_TYPE_UNKNOWN;
            }
            if (appMode < APP_MODE_UNKNOWN || appMode > APP_MODE_WATCH_ONLY) {
                appMode = APP_MODE_UNKNOWN;
            }
        }

        @Override
        public String toString() {
            return "CompactAppRecord[redacted]";
        }
    }

    record AppInfoRecord(
            String bundleId,
            String displayName,
            Map<String, String> localizedNames,
            String shortVersion,
            String bundleVersion,
            int appType,
            int appMode,
            String companionBundleId,
            String teamId,
            String watchKitVersion,
            String minimumOsVersion,
            boolean beta,
            boolean profileValidated,
            Boolean isDeletable,
            Boolean supportsAlwaysOnDisplay) {
        AppInfoRecord {
            if (!validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid app info bundle identifier");
            }
            String sanitizedName = sanitizeOptional(displayName, MAX_DISPLAY_NAME_CHARS);
            Map<String, String> safeLocalized = sanitizeLocalizedNames(localizedNames);
            if (sanitizedName == null) {
                sanitizedName = resolveFallbackDisplayName(bundleId, safeLocalized);
            }
            displayName = sanitizedName;
            localizedNames = Collections.unmodifiableMap(safeLocalized);
            shortVersion = sanitizeOptional(shortVersion, MAX_VERSION_CHARS);
            bundleVersion = sanitizeOptional(bundleVersion, MAX_VERSION_CHARS);
            if (appType < APP_TYPE_UNKNOWN || appType > APP_TYPE_USER) {
                appType = APP_TYPE_UNKNOWN;
            }
            if (appMode < APP_MODE_UNKNOWN || appMode > APP_MODE_WATCH_ONLY) {
                appMode = APP_MODE_UNKNOWN;
            }
            companionBundleId = validBundleId(companionBundleId) ? companionBundleId : null;
            teamId = sanitizeOptional(teamId, MAX_VERSION_CHARS);
            watchKitVersion = sanitizeOptional(watchKitVersion, 32);
            minimumOsVersion = sanitizeOptional(minimumOsVersion, 32);
        }

        @Override
        public String toString() {
            return "AppInfoRecord[redacted]";
        }
    }

    record InboundMessage(
            int type,
            String databaseUuid,
            Long databaseSequence,
            String removabilityUuid,
            Long removabilitySequence,
            List<CompactAppRecord> compactApps,
            List<String> placeholders,
            List<String> bundleIds,
            List<AppInfoRecord> appInfos,
            Map<String, Integer> removabilityByBundleId,
            String singleBundleId,
            Integer singleRemovability,
            Boolean userInitiated,
            String errorDomain,
            Long errorCode,
            String errorMessage,
            boolean errorObjectPresent) {
        InboundMessage {
            compactApps = compactApps == null ? List.of() : List.copyOf(compactApps);
            placeholders = placeholders == null ? List.of() : List.copyOf(placeholders);
            bundleIds = bundleIds == null ? List.of() : List.copyOf(bundleIds);
            appInfos = appInfos == null ? List.of() : List.copyOf(appInfos);
            removabilityByBundleId = removabilityByBundleId == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(removabilityByBundleId));
        }

        boolean hasUninstallError() {
            return errorDomain != null
                    || (errorCode != null && errorCode != 0L)
                    || errorObjectPresent
                    || errorMessage != null;
        }

        boolean hasInstallError() {
            return errorCode != null && errorCode != 0L;
        }

        @Override
        public String toString() {
            return "InboundMessage[T=" + type
                    + ", IA=" + compactApps.size()
                    + ", IP=" + placeholders.size()
                    + ", BL=" + bundleIds.size()
                    + ", IL=" + appInfos.size()
                    + ", RA=" + removabilityByBundleId.size() + "]";
        }
    }

    record InstallProfileResponse(Long errorCode, Long misErrorCode) {
        boolean isSuccess() {
            return errorCode == null || errorCode == 0L;
        }

        @Override
        public String toString() {
            return "InstallProfileResponse[errorCode=" + errorCode + ", misErrorCode=" + misErrorCode + "]";
        }
    }

    record FetchProfilesResponse(
            List<WatchAppInstallCodec.ProvisioningProfileSummary> profiles,
            Long misErrorCode) {
        FetchProfilesResponse {
            profiles = profiles == null ? List.of() : List.copyOf(profiles);
        }

        boolean isSuccess() {
            return misErrorCode == null || misErrorCode == 0L;
        }

        @Override
        public String toString() {
            return "FetchProfilesResponse[count=" + profiles.size() + ", misErrorCode=" + misErrorCode + "]";
        }
    }

    record RemoveProfileResponse(Long errorCode, Long misErrorCode) {
        boolean isSuccess() {
            return errorCode == null || errorCode == 0L;
        }

        @Override
        public String toString() {
            return "RemoveProfileResponse[errorCode=" + errorCode + ", misErrorCode=" + misErrorCode + "]";
        }
    }

    private AppSyncConduitCodec() {
    }

    static boolean isTopic(String topic) {
        return IdsApplicationRoute.isAppSyncConduitTopic(topic);
    }

    /**
     * Compares two dot-separated non-negative numeric OS version strings (e.g. {@code "7.6.2"},
     * {@code "8.0"}, {@code "10.3"}, {@code "26.2"}). Ignores an optional trailing non-digit
     * build/prerelease suffix after a valid leading numeric version and returns {@code null}
     * if either input is null, blank, or malformed.
     */
    static Integer compareNumericVersion(String left, String right) {
        int[] leftParts = parseNumericVersion(left);
        int[] rightParts = parseNumericVersion(right);
        if (leftParts == null || rightParts == null) {
            return null;
        }
        int maxLen = Math.max(leftParts.length, rightParts.length);
        for (int i = 0; i < maxLen; i++) {
            int lv = i < leftParts.length ? leftParts[i] : 0;
            int rv = i < rightParts.length ? rightParts[i] : 0;
            int cmp = Integer.compare(lv, rv);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    /**
     * True when the peer uses legacy V1 {@code com.apple.private.alloy.appsyncconduit} (Class D)
     * and {@code com.apple.private.alloy.appconduit} ({@code watchOS < 8.0} or
     * {@link CompanionProtocolProfile#IOS_LEGACY_S3_PRE_8}).
     */
    static boolean usesLegacyService(String peerProductVersion, CompanionProtocolProfile profile) {
        Integer cmp = compareNumericVersion(peerProductVersion, "8.0");
        if (cmp != null) {
            return cmp < 0;
        }
        return profile == CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8;
    }

    /**
     * True when the peer supports {@code IXAppRemovability} RPCs ({@code T=34/35}, {@code T=33},
     * {@code RU/RS} on {@code T=1}): {@code watchOS >= 10.3}. Fails closed ({@code false}) on
     * {@link CompanionProtocolProfile#IOS_LEGACY_S3_PRE_8} and
     * {@link CompanionProtocolProfile#IOS_LEGACY_S3} until a version {@code >= 10.3} is observed.
     */
    static boolean supportsRemovability(String peerProductVersion, CompanionProtocolProfile profile) {
        Integer cmp = compareNumericVersion(peerProductVersion, "10.3");
        if (cmp != null) {
            return cmp >= 0;
        }
        if (profile == CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8
                || profile == CompanionProtocolProfile.IOS_LEGACY_S3) {
            return false;
        }
        return true;
    }

    private static int[] parseNumericVersion(String raw) {
        if (raw == null) {
            return null;
        }
        int len = raw.length();
        for (int k = 0; k < len; k++) {
            if (Character.isISOControl(raw.charAt(k))) {
                return null;
            }
        }
        int i = 0;
        while (i < len && (raw.charAt(i) == ' ' || raw.charAt(i) == '\t')) {
            i++;
        }
        if (i >= len) {
            return null;
        }
        int[] segments = new int[MAX_VERSION_SEGMENTS];
        int count = 0;
        while (true) {
            if (count >= MAX_VERSION_SEGMENTS || i >= len) {
                return null;
            }
            char first = raw.charAt(i);
            if (first < '0' || first > '9') {
                return null;
            }
            int value = 0;
            while (i < len) {
                char c = raw.charAt(i);
                if (c < '0' || c > '9') {
                    break;
                }
                value = value * 10 + (c - '0');
                if (value > MAX_VERSION_SEGMENT_VALUE) {
                    return null;
                }
                i++;
            }
            segments[count++] = value;
            if (i < len && raw.charAt(i) == '.') {
                i++;
                continue;
            }
            break;
        }
        if (i < len) {
            char next = raw.charAt(i);
            boolean validSuffixLead = next == ' ' || next == '\t' || next == '-' || next == '_'
                    || next == '(' || next == '+'
                    || (next >= 'A' && next <= 'Z')
                    || (next >= 'a' && next <= 'z');
            if (!validSuffixLead) {
                return null;
            }
        }
        int[] result = new int[count];
        System.arraycopy(segments, 0, result, 0, count);
        return result;
    }

    static boolean validProfileUuid(String uuid) {
        if (uuid == null || uuid.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(uuid).toString().equalsIgnoreCase(uuid);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static boolean validBundleId(String bundleId) {
        if (bundleId == null || bundleId.isEmpty() || bundleId.length() > 255) {
            return false;
        }
        if (bundleId.contains("..")) {
            return false;
        }
        boolean hasAlnum = false;
        for (int i = 0; i < bundleId.length(); i++) {
            char c = bundleId.charAt(i);
            boolean alnum = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9');
            if (alnum) {
                hasAlnum = true;
            } else if (c != '.' && c != '_' && c != '-') {
                return false;
            }
        }
        return hasAlnum;
    }

    static String emptyCatalogDatabaseUuid(UUID pair) {
        if (pair == null) {
            throw new IllegalArgumentException("Missing catalog owner");
        }
        return UUID.nameUUIDFromBytes(("awc-empty-companion-catalog-v1/" + pair)
                .getBytes(StandardCharsets.US_ASCII))
                .toString()
                .toUpperCase(Locale.ROOT);
    }

    static byte[] encodeEmptyCompanionCatalogReply(int requestType, String emptyDbUuid) {
        String uuid = requireCanonicalUuid(emptyDbUuid);
        Map<String, Object> reply = new LinkedHashMap<>();
        if (requestType == TYPE_FETCH_BUNDLE_IDS) {
            reply.put("T", TYPE_FETCH_BUNDLE_IDS_RESPONSE);
            reply.put("DBU", uuid);
            reply.put("DBS", 0L);
            reply.put("BL", List.of());
            return AppleBinaryPropertyList.encode(reply);
        }
        if (requestType == TYPE_FETCH_APP_EVENTS) {
            reply.put("T", TYPE_FETCH_APP_EVENTS_RESPONSE);
            reply.put("DBU", uuid);
            reply.put("DBS", 1L);
            reply.put("AE", List.of());
            return AppleBinaryPropertyList.encode(reply);
        }
        if (requestType == TYPE_FETCH_APP_INFO) {
            reply.put("T", TYPE_FETCH_APP_INFO_RESPONSE);
            reply.put("DBU", uuid);
            reply.put("DBS", 0L);
            reply.put("IL", List.of());
            return AppleBinaryPropertyList.encode(reply);
        }
        return null;
    }

    static byte[] encodeReunionSync(
            String phoneDbUuid,
            long phoneDbSeq,
            String removabilityUuid,
            Long removabilitySeq) {
        String uuid = requireCanonicalUuid(phoneDbUuid);
        if (phoneDbSeq < 0L) {
            throw new IllegalArgumentException("Invalid database sequence");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_REUNION_SYNC);
        body.put("DBU", uuid);
        body.put("DBS", phoneDbSeq);
        if (removabilityUuid != null && removabilitySeq != null && removabilitySeq >= 0L) {
            body.put("RU", requireCanonicalUuid(removabilityUuid));
            body.put("RS", removabilitySeq);
        }
        return AppleBinaryPropertyList.encode(body);
    }

    static byte[] encodeFetchBundleIdList() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_FETCH_BUNDLE_IDS);
        return AppleBinaryPropertyList.encode(body);
    }

    static byte[] encodeFetchAppInfo(List<String> bundleIds) {
        List<String> valid = requireBundleIdList(bundleIds, FETCH_APP_INFO_BATCH_SIZE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_FETCH_APP_INFO);
        body.put("BL", valid);
        return AppleBinaryPropertyList.encode(body);
    }

    static byte[] encodeFetchAvailableSystemApps(List<String> bundleIds) {
        List<String> valid = requireBundleIdList(bundleIds, WatchAppCatalogCodec.MAX_AVAILABLE_SYSTEM);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_FETCH_AVAILABLE_SYSTEM_APPS);
        body.put("BL", valid);
        return AppleBinaryPropertyList.encode(body);
    }

    static byte[] encodeDefaultAppsList() {
        return encodeFetchAvailableSystemApps(DEFAULT_WATCH_APPS);
    }

    static byte[] encodeFetchRemovability() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_FETCH_REMOVABILITY);
        return AppleBinaryPropertyList.encode(body);
    }

    static byte[] encodeSyncFinished() {
        return encodeFetchRemovability();
    }

    /** Uninstall request {@code T=3}: strictly {@code {T: 3, BL: [bundleId]}} with NO {@code UI} key. */
    static byte[] encodeUninstall(String bundleId) {
        if (!validBundleId(bundleId)) {
            throw new IllegalArgumentException("Invalid uninstall bundle identifier");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_UNINSTALL);
        body.put("BL", List.of(bundleId));
        return AppleBinaryPropertyList.encode(body);
    }

    /** Built-in system app reinstall {@code T=21}: exact 5 wire keys verified in iOS 26.2 appconduitd. */
    static byte[] encodeInstallSystemApps(List<String> bundleIds) {
        List<String> valid = requireBundleIdList(bundleIds, 16);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_INSTALL_SYSTEM_APP);
        body.put("BL", valid);
        body.put("SD", Map.of());
        body.put("DL", Boolean.TRUE);
        body.put("UI", Boolean.TRUE);
        return AppleBinaryPropertyList.encode(body);
    }

    /** Provisioning profile install request {@code T=6}: {@code {T: 6, PD: <raw bytes <= 128 KiB>}}. */
    static byte[] encodeInstallProfile(byte[] profileBytes) {
        if (profileBytes == null || profileBytes.length == 0 || profileBytes.length > MAX_PROFILE_BYTES) {
            throw new IllegalArgumentException("Invalid provisioning profile size");
        }
        byte[] copy = profileBytes.clone();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("T", TYPE_INSTALL_PROFILE);
            body.put("PD", copy);
            return AppleBinaryPropertyList.encode(body);
        } finally {
            java.util.Arrays.fill(copy, (byte) 0);
        }
    }

    /** Provisioning profiles fetch request {@code T=8}: {@code {T: 8}} or {@code {T: 8, BI: bundleId}}. */
    static byte[] encodeFetchProfiles(String bundleId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_FETCH_PROFILES);
        if (bundleId != null && !bundleId.isEmpty()) {
            if (!validBundleId(bundleId)) {
                throw new IllegalArgumentException("Invalid fetch profiles bundle identifier");
            }
            body.put("BI", bundleId);
        }
        return AppleBinaryPropertyList.encode(body);
    }

    /** Provisioning profile removal request {@code T=12}: {@code {T: 12, PI: profileUuid}}. */
    static byte[] encodeRemoveProfile(String profileUuid) {
        if (!validProfileUuid(profileUuid)) {
            throw new IllegalArgumentException("Invalid profile UUID");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_REMOVE_PROFILE);
        body.put("PI", profileUuid);
        return AppleBinaryPropertyList.encode(body);
    }

    static InstallProfileResponse decodeInstallProfileResponse(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_INBOUND_BYTES) {
            throw new IllegalArgumentException("Invalid install profile response length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Install profile response is not a dictionary");
            }
            Long type = readLong(map.get("T"));
            if (type == null || type != TYPE_INSTALL_PROFILE_RESPONSE) {
                throw new IllegalArgumentException("Unexpected install profile response type");
            }
            return new InstallProfileResponse(readLong(map.get("E")), normalizeMisErrorCode(map.get("MISE")));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static FetchProfilesResponse decodeFetchProfilesResponse(byte[] payload, long nowMs) {
        if (payload == null || payload.length == 0 || payload.length > MAX_INBOUND_BYTES) {
            throw new IllegalArgumentException("Invalid fetch profiles response length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Fetch profiles response is not a dictionary");
            }
            Long type = readLong(map.get("T"));
            if (type == null || type != TYPE_FETCH_PROFILES_RESPONSE) {
                throw new IllegalArgumentException("Unexpected fetch profiles response type");
            }
            Long misError = normalizeMisErrorCode(map.get("MISE"));
            List<WatchAppInstallCodec.ProvisioningProfileSummary> summaries = new ArrayList<>();
            Object rawPx = map.get("PX");
            if (rawPx instanceof Map<?, ?> pxMap) {
                for (Map.Entry<?, ?> entry : pxMap.entrySet()) {
                    if (summaries.size() >= WatchAppInstallCodec.MAX_PROFILES) {
                        break;
                    }
                    String key = entry.getKey() instanceof String s ? s : null;
                    WatchAppInstallCodec.ProvisioningProfileSummary summary =
                            WatchAppInstallCodec.extractProfileSummary(key, entry.getValue(), nowMs);
                    if (summary != null) {
                        summaries.add(summary);
                    }
                }
            }
            return new FetchProfilesResponse(summaries, misError);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static RemoveProfileResponse decodeRemoveProfileResponse(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_INBOUND_BYTES) {
            throw new IllegalArgumentException("Invalid remove profile response length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("Remove profile response is not a dictionary");
            }
            Long type = readLong(map.get("T"));
            if (type == null || type != TYPE_REMOVE_PROFILE_RESPONSE) {
                throw new IllegalArgumentException("Unexpected remove profile response type");
            }
            return new RemoveProfileResponse(readLong(map.get("E")), normalizeMisErrorCode(map.get("MISE")));
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static byte[] encodeAckAppEvents(String dbUuid, long dbSeq) {
        String uuid = requireCanonicalUuid(dbUuid);
        if (dbSeq < 0L) {
            throw new IllegalArgumentException("Invalid acknowledgement sequence");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("T", TYPE_ACK_APP_EVENTS);
        body.put("DBU", uuid);
        body.put("DBS", dbSeq);
        return AppleBinaryPropertyList.encode(body);
    }

    static long expiryForUnixMillis(long unixMillis) {
        return expiryForUnixMillis(unixMillis, DEFAULT_EXPIRY_TTL_SECONDS);
    }

    static long expiryForUnixMillis(long unixMillis, long ttlSeconds) {
        long clampedTtl = Math.max(1L, Math.min(ttlSeconds, 86_400L));
        long appleSeconds = (unixMillis / 1000L) - APPLE_EPOCH_OFFSET_SECONDS + clampedTtl;
        if (appleSeconds < 1L) {
            return clampedTtl;
        }
        return Math.min(appleSeconds, 0xffff_ffffL);
    }

    static int peekMessageType(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_INBOUND_BYTES) {
            throw new IllegalArgumentException("Invalid AppSync payload length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("AppSync root is not a dictionary");
            }
            Long type = readLong(map.get("T"));
            if (type == null || type < 1L || type > 255L) {
                throw new IllegalArgumentException("Invalid AppSync message type");
            }
            return type.intValue();
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    static InboundMessage decodeInbound(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_INBOUND_BYTES) {
            throw new IllegalArgumentException("Invalid AppSync payload length");
        }
        Object decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
        try {
            if (!(decoded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("AppSync root is not a dictionary");
            }
            Long rawType = readLong(map.get("T"));
            if (rawType == null || rawType < 1L || rawType > 255L) {
                throw new IllegalArgumentException("Invalid AppSync message type");
            }
            int type = rawType.intValue();
            String dbu = optionalUuid(map.get("DBU"));
            Long dbs = readNonNegativeLong(map.get("DBS"));
            String ru = optionalUuid(map.get("RU"));
            Long rs = readNonNegativeLong(map.get("RS"));

            List<CompactAppRecord> compactApps = parseCompactApps(map.get("IA"));
            List<String> placeholders = parseBundleIdList(map.get("IP"), WatchAppCatalogCodec.MAX_INSTALLED);
            List<String> bundleIds = parseBundleIdList(map.get("BL"), WatchAppCatalogCodec.MAX_INSTALLED);
            List<AppInfoRecord> appInfos = parseAppInfos(map.get("IL"));
            Map<String, Integer> removabilityMap = parseRemovabilityMap(map.get("RA"));

            String singleBundleId = map.get("BI") instanceof String bi && validBundleId(bi) ? bi : null;
            Long rawR = readLong(map.get("R"));
            Integer singleRemovability = (rawR != null && rawR >= REMOVABILITY_UNKNOWN && rawR <= REMOVABILITY_NOT_POSSIBLE)
                    ? rawR.intValue()
                    : null;
            Boolean ui = map.get("UI") instanceof Boolean flag ? flag : null;
            String errorDomain = sanitizeOptional(map.get("ED") instanceof String s ? s : null, MAX_ERROR_DOMAIN_CHARS);
            Long errorCode = readLong(map.get("E"));
            String errorMessage = sanitizeOptional(map.get("EM") instanceof String s ? s : null, MAX_DISPLAY_NAME_CHARS);
            boolean errorObjectPresent = map.containsKey("EO") && map.get("EO") != null;

            return new InboundMessage(
                    type,
                    dbu,
                    dbs,
                    ru,
                    rs,
                    compactApps,
                    placeholders,
                    bundleIds,
                    appInfos,
                    removabilityMap,
                    singleBundleId,
                    singleRemovability,
                    ui,
                    errorDomain,
                    errorCode,
                    errorMessage,
                    errorObjectPresent);
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    /** Metadata-only diagnostic summary (never logs user app names or raw bodies). */
    static String describeInbound(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return "empty";
        }
        Object decoded = null;
        try {
            decoded = AppleBinaryPropertyList.decodeBounded(payload, MAX_INBOUND_BYTES, MAX_INBOUND_OBJECTS);
            if (!(decoded instanceof Map<?, ?> map)) {
                return "root=" + (decoded == null ? "null" : decoded.getClass().getSimpleName());
            }
            Object t = map.get("T");
            List<String> keys = new ArrayList<>();
            for (Object key : map.keySet()) {
                if (key instanceof String name && name.matches("[A-Za-z0-9_.$-]{1,64}")) {
                    keys.add(name);
                }
            }
            Collections.sort(keys);
            StringBuilder summary = new StringBuilder();
            summary.append("T=").append(t instanceof Number ? t : "none");
            summary.append(" keys=").append(keys);
            for (String listKey : new String[]{"IA", "IP", "BL", "IL", "RA", "PX"}) {
                Object value = map.get(listKey);
                if (value instanceof List<?> list) {
                    summary.append(' ').append(listKey).append("Count=").append(list.size());
                    if ("BL".equals(listKey)) {
                        if (list.contains("com.apple.NanoCalendar")) summary.append(" watchCalendar=true");
                        if (list.contains("com.apple.mobilecal")) summary.append(" phoneCalendar=true");
                    }
                } else if (value instanceof Map<?, ?> sub) {
                    summary.append(' ').append(listKey).append("Count=").append(sub.size());
                }
            }
            return summary.toString();
        } catch (RuntimeException malformed) {
            return "undecodable bytes=" + payload.length;
        } finally {
            IdsMessageProtectionIdentity.wipeValues(decoded);
        }
    }

    private static List<CompactAppRecord> parseCompactApps(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("Invalid IA list");
        }
        List<CompactAppRecord> out = new ArrayList<>(Math.min(list.size(), WatchAppCatalogCodec.MAX_INSTALLED));
        for (Object item : list) {
            if (out.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            if (!(item instanceof Map<?, ?> entry)) {
                continue;
            }
            Object rawBid = entry.get("B");
            if (!(rawBid instanceof String bid) || !validBundleId(bid)) {
                continue;
            }
            String bundleVersion = entry.get("V") instanceof String s ? s : null;
            String shortVersion = entry.get("RI") instanceof String s ? s : null;
            String companion = entry.get("C") instanceof String s ? s : null;
            int appType = parseAppType(entry.get("K"));
            int appMode = parseAppMode(entry.get("W"));
            out.add(new CompactAppRecord(bid, bundleVersion, shortVersion, companion, appType, appMode));
        }
        return out;
    }

    private static List<String> parseBundleIdList(Object raw, int maxEntries) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("Invalid bundle ID list");
        }
        List<String> out = new ArrayList<>(Math.min(list.size(), maxEntries));
        for (Object item : list) {
            if (out.size() >= maxEntries) {
                break;
            }
            if (item instanceof String bid && validBundleId(bid)) {
                out.add(bid);
            }
        }
        return out;
    }

    private static List<AppInfoRecord> parseAppInfos(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("Invalid IL list");
        }
        List<AppInfoRecord> out = new ArrayList<>(Math.min(list.size(), WatchAppCatalogCodec.MAX_INSTALLED));
        for (Object item : list) {
            if (out.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            if (!(item instanceof Map<?, ?> dict)) {
                continue;
            }
            Object rawBid = dict.get("CFBundleIdentifier");
            if (!(rawBid instanceof String bid) || !validBundleId(bid)) {
                continue;
            }
            String rawName = dict.get("n") instanceof String s ? s : null;
            Map<String, String> localized = extractLocalizedNames(dict.get("localizedInfoPlistStrings"));
            String shortVersion = dict.get("CFBundleShortVersionString") instanceof String s ? s : null;
            String bundleVersion = dict.get("CFBundleVersion") instanceof String s ? s : null;
            int appType = parseAppType(dict.get("applicationType"));
            int appMode = parseAppMode(dict.get("applicationMode"));
            String companion = dict.get("SPContainerAppBundleId") instanceof String s ? s : null;
            String teamId = dict.get("SPApplicationTeamID") instanceof String s ? s : null;
            String watchKitVersion = dict.get("WKWatchKitVersion") instanceof String s ? s : null;
            String minimumOsVersion = dict.get("MinimumOSVersion") instanceof String s ? s : null;
            boolean beta = Boolean.TRUE.equals(dict.get("WKBetaAppKey"));
            boolean profileValidated = Boolean.TRUE.equals(dict.get("validatedByProfile"));
            Boolean isDeletable = dict.get("isDeletable") instanceof Boolean flag ? flag : null;
            Boolean alwaysOn = dict.get("ACXSupportsAlwaysOnDisplayKey") instanceof Boolean flag ? flag : null;
            out.add(new AppInfoRecord(
                    bid,
                    rawName,
                    localized,
                    shortVersion,
                    bundleVersion,
                    appType,
                    appMode,
                    companion,
                    teamId,
                    watchKitVersion,
                    minimumOsVersion,
                    beta,
                    profileValidated,
                    isDeletable,
                    alwaysOn));
        }
        return out;
    }

    private static Map<String, Integer> parseRemovabilityMap(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Invalid RA map");
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (out.size() >= WatchAppCatalogCodec.MAX_INSTALLED) {
                break;
            }
            if (!(entry.getKey() instanceof String bid) || !validBundleId(bid)) {
                continue;
            }
            Long value = readLong(entry.getValue());
            if (value != null && value >= REMOVABILITY_UNKNOWN && value <= REMOVABILITY_NOT_POSSIBLE) {
                out.put(bid, value.intValue());
            }
        }
        return out;
    }

    private static Map<String, String> extractLocalizedNames(Object raw) {
        if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> displayNames = new LinkedHashMap<>();
        Map<String, String> bundleNames = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String outerKey) || !(entry.getValue() instanceof Map<?, ?> sub)) {
                continue;
            }
            if ("CFBundleDisplayName".equals(outerKey) || "CFBundleName".equals(outerKey)) {
                Map<String, String> target = "CFBundleDisplayName".equals(outerKey) ? displayNames : bundleNames;
                for (Map.Entry<?, ?> locEntry : sub.entrySet()) {
                    if (locEntry.getKey() instanceof String rawLocale && locEntry.getValue() instanceof String rawVal) {
                        String norm = normalizeLocaleKey(rawLocale);
                        String clean = sanitizeOptional(rawVal, MAX_DISPLAY_NAME_CHARS);
                        if (norm != null && clean != null) {
                            putPreferredLocaleValue(target, norm, rawLocale, clean);
                        }
                    }
                }
            } else {
                String norm = normalizeLocaleKey(outerKey);
                if (norm == null) {
                    continue;
                }
                if (sub.get("CFBundleDisplayName") instanceof String rawDisplay) {
                    String clean = sanitizeOptional(rawDisplay, MAX_DISPLAY_NAME_CHARS);
                    if (clean != null) {
                        putPreferredLocaleValue(displayNames, norm, outerKey, clean);
                    }
                }
                if (sub.get("CFBundleName") instanceof String rawBundle) {
                    String clean = sanitizeOptional(rawBundle, MAX_DISPLAY_NAME_CHARS);
                    if (clean != null) {
                        putPreferredLocaleValue(bundleNames, norm, outerKey, clean);
                    }
                }
            }
        }
        Map<String, String> merged = new LinkedHashMap<>();
        for (String locale : new String[]{"", "en", "ru", "zh", "zh-Hans", "zh-Hant", "ko"}) {
            if (merged.size() >= MAX_LOCALIZED_NAMES) {
                break;
            }
            String value = displayNames.get(locale);
            if (value == null) {
                value = bundleNames.get(locale);
            }
            if (value != null) {
                merged.put(locale, value);
            }
        }
        return merged;
    }

    private static void putPreferredLocaleValue(
            Map<String, String> target,
            String normalizedLocale,
            String rawLocale,
            String value) {
        if (!target.containsKey(normalizedLocale) || normalizedLocale.equalsIgnoreCase(rawLocale)) {
            target.put(normalizedLocale, value);
        }
    }

    static String normalizeLocaleKey(String rawLocale) {
        if (rawLocale == null) {
            return null;
        }
        String trimmed = rawLocale.trim();
        if (trimmed.isEmpty() || "Base".equalsIgnoreCase(trimmed)) {
            return "";
        }
        String canon = trimmed.replace('_', '-');
        String lower = canon.toLowerCase(Locale.ROOT);
        if ("en".equals(lower) || lower.startsWith("en-")) {
            return "en";
        }
        if ("ru".equals(lower) || lower.startsWith("ru-")) {
            return "ru";
        }
        if ("ko".equals(lower) || lower.startsWith("ko-")) {
            return "ko";
        }
        if ("zh".equals(lower)) {
            return "zh";
        }
        if (lower.startsWith("zh-hans") || lower.equals("zh-cn") || lower.equals("zh-sg")) {
            return "zh-Hans";
        }
        if (lower.startsWith("zh-hant") || lower.equals("zh-tw")
                || lower.equals("zh-hk") || lower.equals("zh-mo")) {
            return "zh-Hant";
        }
        return null;
    }

    static Map<String, String> sanitizeLocalizedNames(Map<String, String> localizedNames) {
        if (localizedNames == null || localizedNames.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : localizedNames.entrySet()) {
            if (out.size() >= MAX_LOCALIZED_NAMES) {
                break;
            }
            String key = entry.getKey();
            if (key == null || !ALLOWED_LOCALES.contains(key)) {
                throw new IllegalArgumentException("Unsupported localized name locale");
            }
            String clean = sanitizeOptional(entry.getValue(), MAX_DISPLAY_NAME_CHARS);
            if (clean == null) {
                throw new IllegalArgumentException("Blank localized app name");
            }
            out.put(key, clean);
        }
        return out;
    }

    private static String resolveFallbackDisplayName(String bundleId, Map<String, String> localized) {
        if (localized != null && !localized.isEmpty()) {
            if (localized.containsKey("en")) return localized.get("en");
            if (localized.containsKey("")) return localized.get("");
            return localized.values().iterator().next();
        }
        return bundleId;
    }

    static boolean isUnicodeTrimWhitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\uFEFF';
    }

    static String sanitizeOptional(String raw, int maxChars) {
        if (raw == null || maxChars <= 0) {
            return null;
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), maxChars));
        boolean seenNonWhitespace = false;
        for (int i = 0; i < raw.length() && out.length() < maxChars; i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) {
                continue;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1))) {
                    if (out.length() + 2 > maxChars) {
                        break;
                    }
                    out.append(c).append(raw.charAt(i + 1));
                    seenNonWhitespace = true;
                    i++;
                }
                continue;
            }
            if (Character.isLowSurrogate(c)) {
                continue;
            }
            if (!seenNonWhitespace && isUnicodeTrimWhitespace(c)) {
                continue;
            }
            seenNonWhitespace = true;
            out.append(c);
        }
        int end = out.length();
        while (end > 0 && isUnicodeTrimWhitespace(out.charAt(end - 1))) {
            end--;
        }
        return end == 0 ? null : out.substring(0, end);
    }

    private static int parseAppType(Object raw) {
        Long value = readLong(raw);
        if (value != null && value >= APP_TYPE_UNKNOWN && value <= APP_TYPE_USER) {
            return value.intValue();
        }
        if (raw instanceof String text) {
            if ("System".equalsIgnoreCase(text) || "_LSSystemApplicationType".equals(text)) {
                return APP_TYPE_SYSTEM;
            }
            if ("User".equalsIgnoreCase(text) || "_LSUserApplicationType".equals(text)) {
                return APP_TYPE_USER;
            }
        }
        return APP_TYPE_UNKNOWN;
    }

    private static int parseAppMode(Object raw) {
        Long value = readLong(raw);
        if (value != null && value >= APP_MODE_UNKNOWN && value <= APP_MODE_WATCH_ONLY) {
            return value.intValue();
        }
        return APP_MODE_UNKNOWN;
    }

    static Long normalizeMisErrorCode(Object raw) {
        Long value = readLong(raw);
        if (value == null) {
            return null;
        }
        if (value >= 0x8000_0000L && value <= 0xFFFF_FFFFL) {
            return (long) value.intValue();
        }
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value;
    }

    private static Long readLong(Object raw) {
        if (raw instanceof Long value) {
            return value;
        }
        if (raw instanceof Integer value) {
            return value.longValue();
        }
        if (raw instanceof Short value) {
            return value.longValue();
        }
        if (raw instanceof Byte value) {
            return value.longValue();
        }
        return null;
    }

    private static Long readNonNegativeLong(Object raw) {
        Long value = readLong(raw);
        return value != null && value >= 0L ? value : null;
    }

    private static String optionalUuid(Object raw) {
        if (!(raw instanceof String text) || text.isEmpty()) {
            return null;
        }
        try {
            UUID parsed = UUID.fromString(text);
            return parsed.toString().equalsIgnoreCase(text)
                    ? parsed.toString().toUpperCase(Locale.ROOT)
                    : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String requireCanonicalUuid(String value) {
        String parsed = optionalUuid(value);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid canonical UUID");
        }
        return parsed;
    }

    private static List<String> requireBundleIdList(List<String> bundleIds, int maxCount) {
        if (bundleIds == null || bundleIds.isEmpty() || bundleIds.size() > maxCount) {
            throw new IllegalArgumentException("Invalid bundle ID list size");
        }
        List<String> copy = new ArrayList<>(bundleIds.size());
        for (String bid : bundleIds) {
            if (!validBundleId(bid)) {
                throw new IllegalArgumentException("Invalid bundle identifier");
            }
            copy.add(bid);
        }
        return Collections.unmodifiableList(copy);
    }
}
