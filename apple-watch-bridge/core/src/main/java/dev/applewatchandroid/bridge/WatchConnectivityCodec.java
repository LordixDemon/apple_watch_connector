package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded JSON/IPC codec and command parser for Phase M5 WatchConnectivity
 * ({@code BRIDGE_WC_V1:} / {@code DESKTOP_WC_V1:}, {@code BRIDGE_WC_EVENT_V1:} /
 * {@code DESKTOP_WC_EVENT_V1:}, frozen combined {@code getWatchConnectivityState}
 * JSON, and staged raw HAL commands {@code WC_SET_ALLOWLIST:},
 * {@code WC_SEND_STAGED:}, {@code WC_CANCEL_TRANSFER:}).
 */
final class WatchConnectivityCodec {
    static final int VERSION = 1;

    static final String BRIDGE_STATE_PREFIX = "BRIDGE_WC_V1:";
    static final String DESKTOP_STATE_PREFIX = "DESKTOP_WC_V1:";
    static final String BRIDGE_EVENT_PREFIX = "BRIDGE_WC_EVENT_V1:";
    static final String DESKTOP_EVENT_PREFIX = "DESKTOP_WC_EVENT_V1:";

    static final String CMD_SET_ALLOWLIST_PREFIX = "WC_SET_ALLOWLIST:";
    static final String CMD_SEND_STAGED_PREFIX = "WC_SEND_STAGED:";
    static final String CMD_CANCEL_TRANSFER_PREFIX = "WC_CANCEL_TRANSFER:";

    static final int MAX_STATE_JSON_BYTES = 32 * 1024;
    static final int MAX_EVENT_JSON_BYTES = 128 * 1024;
    static final int MAX_COMBINED_STATE_JSON_BYTES = 64 * 1024;
    static final int MAX_STAGED_JSON_BYTES = 512 * 1024;
    static final int MAX_MESSAGE_BYTES = 64 * 1024;
    static final int MAX_CONTEXT_BYTES = 256 * 1024;
    static final int MAX_USER_INFO_BYTES = 64 * 1024;
    static final int MAX_METADATA_JSON_BYTES = 32 * 1024;
    static final long MAX_FILE_BYTES = 16L * 1024L * 1024L;
    static final int MAX_ALLOWLIST = 32;
    static final int MAX_DISCOVERED = 64;
    static final int MAX_TRANSFERS = 32;
    static final int MAX_PENDING_CALLERS = 16;
    static final int MAX_DISPLAY_NAME_CHARS = 120;
    static final long MAX_SAFE_JSON_INT = 9_007_199_254_740_992L;
    static final long MAX_EPOCH_MS = 8_640_000_000_000_000L;

    static final Set<String> VALID_CHANNELS = Set.of(
            "message",
            "messageReply",
            "applicationContext",
            "userInfo",
            "complicationUserInfo",
            "file",
            "reachability",
            "transferFinished");

    static final Set<String> VALID_STAGED_OPS = Set.of(
            "sendMessage",
            "sendMessageData",
            "replyMessage",
            "updateApplicationContext",
            "transferUserInfo",
            "transferCurrentComplicationUserInfo",
            "transferFile");

    private static final Set<String> STATE_KEYS = Set.of(
            "version", "pair", "epoch", "revision", "observedAt",
            "daemonReady", "firstUnlocked", "reachableApps", "discoveredApps", "activeTransfers");

    private static final Set<String> TRANSFER_KEYS = Set.of(
            "transferId", "communicationId", "direction", "kind", "bytesTransferred", "totalBytes");

    private static final Set<String> EVENT_KEYS = Set.of(
            "version", "pair", "epoch", "eventId", "communicationId", "channel",
            "requestId", "expectsReply", "dictionaryMessage", "payloadB64",
            "stagedFilePath", "stagedSha256", "fileName", "metadataB64",
            "reachable", "errorCode", "observedAt");

    private static final Set<String> STAGED_COMMAND_KEYS = Set.of(
            "version", "op", "communicationId", "requestId", "expectsReply",
            "dictionaryMessage", "payloadB64", "metadataJson", "fileToken",
            "fileSha256", "fileName", "errorCode");

    private static final Set<String> COMBINED_STATE_KEYS = Set.of(
            "version", "pair", "epoch", "revision", "observedAt",
            "daemonReady", "firstUnlocked", "reachableApps", "discoveredApps",
            "activeTransfers", "bindings", "pendingCallers", "endpoint");

    private static final Set<String> BINDING_KEYS = Set.of(
            "bindingId", "watchAppBundleId", "displayName", "androidPackage",
            "certSha256", "pluginName", "createdAtMs", "connectedClients");

    private static final Set<String> PENDING_CALLER_KEYS = Set.of(
            "androidPackage", "certSha256", "requestedWatchAppBundleId",
            "firstSeenAtMs", "lastSeenAtMs");

    private WatchConnectivityCodec() {
    }

    record StagedRef(String tokenUuid, String sha256Hex) {
        StagedRef {
            if (!isLowercaseCanonicalUuid(tokenUuid)) {
                throw new IllegalArgumentException("Invalid WC staged token UUID");
            }
            if (!isLowercaseSha256Hex(sha256Hex)) {
                throw new IllegalArgumentException("Invalid WC staged SHA-256 hex");
            }
        }

        @Override
        public String toString() {
            return "StagedRef[redacted]";
        }
    }

    record TransferInfo(
            String transferId,
            String communicationId,
            String direction,
            String kind,
            long bytesTransferred,
            long totalBytes) {
        TransferInfo {
            if (!isCanonicalUuid(transferId)) {
                throw new IllegalArgumentException("Invalid transferId");
            }
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(communicationId)) {
                throw new IllegalArgumentException("Invalid transfer communicationId");
            }
            if (!"outgoing".equals(direction) && !"incoming".equals(direction)) {
                throw new IllegalArgumentException("Invalid transfer direction");
            }
            if (!"file".equals(kind) && !"userInfo".equals(kind)) {
                throw new IllegalArgumentException("Invalid transfer kind");
            }
            if (bytesTransferred < 0L || totalBytes < 0L || bytesTransferred > totalBytes
                    || totalBytes > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("Invalid transfer byte counts");
            }
        }

        @Override
        public String toString() {
            return "TransferInfo[dir=" + direction + ", kind=" + kind
                    + ", bytes=" + bytesTransferred + "/" + totalBytes + "]";
        }
    }

    record LiveState(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            boolean daemonReady,
            boolean firstUnlocked,
            List<String> reachableApps,
            List<String> discoveredApps,
            List<TransferInfo> activeTransfers) {
        LiveState {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported WC state version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT
                    || observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid WC revision or observedAt");
            }
            reachableApps = validateSubServiceList(reachableApps, MAX_ALLOWLIST);
            discoveredApps = validateSubServiceList(discoveredApps, MAX_DISCOVERED);
            if (activeTransfers == null) {
                activeTransfers = List.of();
            } else {
                if (activeTransfers.size() > MAX_TRANSFERS) {
                    throw new IllegalArgumentException("Too many active WC transfers");
                }
                for (TransferInfo t : activeTransfers) {
                    Objects.requireNonNull(t, "Null active transfer");
                }
                activeTransfers = List.copyOf(activeTransfers);
            }
        }

        @Override
        public String toString() {
            return "WcLiveState[rev=" + revision + ", daemonReady=" + daemonReady
                    + ", reachable=" + reachableApps.size()
                    + ", discovered=" + discoveredApps.size()
                    + ", transfers=" + activeTransfers.size() + "]";
        }
    }

    record Event(
            int version,
            UUID pair,
            UUID epoch,
            String eventId,
            String communicationId,
            String channel,
            String requestId,
            Boolean expectsReply,
            Boolean dictionaryMessage,
            String payloadB64,
            String stagedFilePath,
            String stagedSha256,
            String fileName,
            String metadataB64,
            Boolean reachable,
            Integer errorCode,
            long observedAt) {
        Event {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported WC event version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (!isCanonicalUuid(eventId)) {
                throw new IllegalArgumentException("Invalid WC eventId");
            }
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(communicationId)) {
                throw new IllegalArgumentException("Invalid WC event communicationId");
            }
            if (channel == null || !VALID_CHANNELS.contains(channel)) {
                throw new IllegalArgumentException("Invalid WC event channel");
            }
            if (requestId != null && !isSafeToken(requestId, 128)) {
                throw new IllegalArgumentException("Invalid WC event requestId");
            }
            if (payloadB64 != null) {
                validateBase64Length(payloadB64, MAX_MESSAGE_BYTES);
            }
            if (metadataB64 != null) {
                validateBase64Length(metadataB64, MAX_METADATA_JSON_BYTES);
            }
            if (stagedFilePath != null && !isSafeRelativeResourcePath(stagedFilePath)) {
                throw new IllegalArgumentException("Invalid WC stagedFilePath");
            }
            if (stagedSha256 != null && !isLowercaseSha256Hex(stagedSha256)) {
                throw new IllegalArgumentException("Invalid WC stagedSha256");
            }
            if (fileName != null && !isSafeFileName(fileName)) {
                throw new IllegalArgumentException("Invalid WC fileName");
            }
            if (errorCode != null && !WatchConnectivityProtoCodec.isValidWcErrorCode(errorCode)) {
                throw new IllegalArgumentException("Invalid WC errorCode");
            }
            if (observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid WC event observedAt");
            }
        }

        @Override
        public String toString() {
            return "WcEvent[channel=" + channel + ", hasPayload=" + (payloadB64 != null)
                    + ", hasStagedFile=" + (stagedFilePath != null) + "]";
        }
    }

    record StagedCommand(
            int version,
            String op,
            String communicationId,
            String requestId,
            Boolean expectsReply,
            Boolean dictionaryMessage,
            String payloadB64,
            String metadataJson,
            String fileToken,
            String fileSha256,
            String fileName,
            Integer errorCode) {
        StagedCommand {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported WC staged command version");
            }
            if (op == null || !VALID_STAGED_OPS.contains(op)) {
                throw new IllegalArgumentException("Unsupported WC staged op");
            }
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(communicationId)) {
                throw new IllegalArgumentException("Invalid WC staged communicationId");
            }
            if (requestId != null && !isSafeToken(requestId, 128)) {
                throw new IllegalArgumentException("Invalid WC staged requestId");
            }
            if (payloadB64 != null) {
                int maxRaw = "updateApplicationContext".equals(op) ? MAX_CONTEXT_BYTES : MAX_MESSAGE_BYTES;
                validateBase64Length(payloadB64, maxRaw);
            }
            if (metadataJson != null && metadataJson.getBytes(StandardCharsets.UTF_8).length > MAX_METADATA_JSON_BYTES) {
                throw new IllegalArgumentException("WC staged metadataJson exceeds 32 KiB");
            }
            if (fileToken != null && !isLowercaseCanonicalUuid(fileToken)) {
                throw new IllegalArgumentException("Invalid WC staged fileToken");
            }
            if (fileSha256 != null && !isLowercaseSha256Hex(fileSha256)) {
                throw new IllegalArgumentException("Invalid WC staged fileSha256");
            }
            if (fileName != null && !isSafeFileName(fileName)) {
                throw new IllegalArgumentException("Invalid WC staged fileName");
            }
            if (errorCode != null && !WatchConnectivityProtoCodec.isValidWcErrorCode(errorCode)) {
                throw new IllegalArgumentException("Invalid WC staged errorCode");
            }
        }

        @Override
        public String toString() {
            return "WcStagedCommand[op=" + op + "]";
        }
    }

    record BindingInfo(
            String bindingId,
            String watchAppBundleId,
            String displayName,
            String androidPackage,
            String certSha256,
            String pluginName,
            long createdAtMs,
            int connectedClients) {
        BindingInfo {
            if (!isCanonicalUuid(bindingId)) {
                throw new IllegalArgumentException("Invalid bindingId");
            }
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(watchAppBundleId)) {
                throw new IllegalArgumentException("Invalid binding watchAppBundleId");
            }
            displayName = sanitizeDisplayString(displayName, MAX_DISPLAY_NAME_CHARS);
            if (androidPackage != null && !isValidPackageName(androidPackage)) {
                throw new IllegalArgumentException("Invalid androidPackage");
            }
            if (certSha256 != null && !isLowercaseSha256Hex(certSha256)) {
                throw new IllegalArgumentException("Invalid certSha256");
            }
            pluginName = sanitizeDisplayString(pluginName, MAX_DISPLAY_NAME_CHARS);
            if (createdAtMs < 0L || createdAtMs > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid binding createdAtMs");
            }
            if (connectedClients < 0 || connectedClients > 1024) {
                throw new IllegalArgumentException("Invalid connectedClients");
            }
        }

        @Override
        public String toString() {
            return "WcBindingInfo[connectedClients=" + connectedClients + "]";
        }
    }

    record PendingCallerInfo(
            String androidPackage,
            String certSha256,
            String requestedWatchAppBundleId,
            long firstSeenAtMs,
            long lastSeenAtMs) {
        PendingCallerInfo {
            if (!isValidPackageName(androidPackage)) {
                throw new IllegalArgumentException("Invalid pending caller androidPackage");
            }
            if (!isLowercaseSha256Hex(certSha256)) {
                throw new IllegalArgumentException("Invalid pending caller certSha256");
            }
            if (requestedWatchAppBundleId != null
                    && !IdsApplicationRoute.isValidWatchConnectivitySubService(requestedWatchAppBundleId)) {
                throw new IllegalArgumentException("Invalid requestedWatchAppBundleId");
            }
            if (firstSeenAtMs < 0L || firstSeenAtMs > MAX_EPOCH_MS
                    || lastSeenAtMs < 0L || lastSeenAtMs > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid pending caller timestamps");
            }
        }

        @Override
        public String toString() {
            return "WcPendingCallerInfo[redacted]";
        }
    }

    record CombinedState(
            int version,
            UUID pair,
            UUID epoch,
            long revision,
            long observedAt,
            boolean daemonReady,
            boolean firstUnlocked,
            List<String> reachableApps,
            List<String> discoveredApps,
            List<TransferInfo> activeTransfers,
            List<BindingInfo> bindings,
            List<PendingCallerInfo> pendingCallers,
            String endpoint) {
        CombinedState {
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported combined WC state version");
            }
            Objects.requireNonNull(pair, "Missing pair");
            if (revision < 0L || revision > MAX_SAFE_JSON_INT
                    || observedAt < 0L || observedAt > MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid combined WC revision or observedAt");
            }
            reachableApps = validateSubServiceList(reachableApps, MAX_ALLOWLIST);
            discoveredApps = validateSubServiceList(discoveredApps, MAX_DISCOVERED);
            if (activeTransfers == null) {
                activeTransfers = List.of();
            } else {
                if (activeTransfers.size() > MAX_TRANSFERS) {
                    throw new IllegalArgumentException("Too many active transfers");
                }
                activeTransfers = List.copyOf(activeTransfers);
            }
            if (bindings == null) {
                bindings = List.of();
            } else {
                if (bindings.size() > MAX_ALLOWLIST) {
                    throw new IllegalArgumentException("Too many WC bindings");
                }
                bindings = List.copyOf(bindings);
            }
            if (pendingCallers == null) {
                pendingCallers = List.of();
            } else {
                if (pendingCallers.size() > MAX_PENDING_CALLERS) {
                    throw new IllegalArgumentException("Too many WC pending callers");
                }
                pendingCallers = List.copyOf(pendingCallers);
            }
            if (endpoint != null) {
                if (endpoint.length() > 512 || hasControlChar(endpoint)) {
                    throw new IllegalArgumentException("Invalid WC endpoint");
                }
            }
        }

        @Override
        public String toString() {
            return "WcCombinedState[rev=" + revision + ", bindings=" + bindings.size()
                    + ", pending=" + pendingCallers.size() + "]";
        }
    }

    // --- Raw HAL Stdin Command Formatters & Parsers ---

    static String formatSetAllowlistCommand(Set<String> allowlist) {
        if (allowlist == null || allowlist.isEmpty()) {
            return CMD_SET_ALLOWLIST_PREFIX;
        }
        if (allowlist.size() > MAX_ALLOWLIST) {
            throw new IllegalArgumentException("Allowlist exceeds max size");
        }
        List<String> sorted = new ArrayList<>(allowlist.size());
        for (String item : allowlist) {
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(item)) {
                throw new IllegalArgumentException("Disallowed WatchConnectivity subService");
            }
            sorted.add(item);
        }
        Collections.sort(sorted);
        return CMD_SET_ALLOWLIST_PREFIX + String.join(",", sorted);
    }

    static Set<String> parseSetAllowlistCommand(String line) {
        if (line == null || !line.startsWith(CMD_SET_ALLOWLIST_PREFIX) || hasControlChar(line)) {
            throw new IllegalArgumentException("Invalid WC_SET_ALLOWLIST command");
        }
        String rest = line.substring(CMD_SET_ALLOWLIST_PREFIX.length()).trim();
        if (rest.isEmpty()) {
            return Collections.emptySet();
        }
        String[] parts = rest.split(",", -1);
        if (parts.length > MAX_ALLOWLIST) {
            throw new IllegalArgumentException("WC_SET_ALLOWLIST exceeds max entries");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : parts) {
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(part)) {
                throw new IllegalArgumentException("Invalid/disallowed WC allowlist entry");
            }
            out.add(part);
        }
        return Collections.unmodifiableSet(out);
    }

    static String formatSendStagedCommand(String tokenUuid, String sha256Hex) {
        StagedRef ref = new StagedRef(tokenUuid, sha256Hex);
        return CMD_SEND_STAGED_PREFIX + ref.tokenUuid() + ":" + ref.sha256Hex();
    }

    static StagedRef parseSendStagedCommand(String line) {
        if (line == null || !line.startsWith(CMD_SEND_STAGED_PREFIX) || hasControlChar(line)) {
            throw new IllegalArgumentException("Invalid WC_SEND_STAGED command");
        }
        String[] parts = line.substring(CMD_SEND_STAGED_PREFIX.length()).split(":", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("Malformed WC_SEND_STAGED arguments");
        }
        return new StagedRef(parts[0], parts[1]);
    }

    static String formatCancelTransferCommand(String transferId) {
        if (!isCanonicalUuid(transferId)) {
            throw new IllegalArgumentException("Invalid transferId");
        }
        return CMD_CANCEL_TRANSFER_PREFIX + transferId;
    }

    static String parseCancelTransferCommand(String line) {
        if (line == null || !line.startsWith(CMD_CANCEL_TRANSFER_PREFIX) || hasControlChar(line)) {
            throw new IllegalArgumentException("Invalid WC_CANCEL_TRANSFER command");
        }
        String transferId = line.substring(CMD_CANCEL_TRANSFER_PREFIX.length()).trim();
        if (!isCanonicalUuid(transferId)) {
            throw new IllegalArgumentException("Invalid WC_CANCEL_TRANSFER UUID");
        }
        return transferId;
    }

    static boolean isRawWcCommand(String line) {
        return line != null
                && (line.startsWith(CMD_SET_ALLOWLIST_PREFIX)
                || line.startsWith(CMD_SEND_STAGED_PREFIX)
                || line.startsWith(CMD_CANCEL_TRANSFER_PREFIX));
    }

    // --- LiveState JSON Encode / Decode (<= 32 KiB) ---

    static byte[] encodeStateUtf8(LiveState state) {
        Objects.requireNonNull(state, "Missing WC live state");
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(state.version())
                .append(",\"pair\":");
        PizBufCodec.appendJsonString(sb, state.pair().toString());
        sb.append(",\"epoch\":");
        PizBufCodec.appendJsonString(sb, state.epoch().toString());
        sb.append(",\"revision\":").append(state.revision())
                .append(",\"observedAt\":").append(state.observedAt())
                .append(",\"daemonReady\":").append(state.daemonReady())
                .append(",\"firstUnlocked\":").append(state.firstUnlocked())
                .append(",\"reachableApps\":");
        appendStringArray(sb, state.reachableApps());
        sb.append(",\"discoveredApps\":");
        appendStringArray(sb, state.discoveredApps());
        sb.append(",\"activeTransfers\":");
        appendTransfersArray(sb, state.activeTransfers());
        sb.append('}');
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_STATE_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("WC live state JSON exceeds 32 KiB");
        }
        return utf8;
    }

    static String encodeStateJson(LiveState state) {
        byte[] utf8 = encodeStateUtf8(state);
        try {
            return new String(utf8, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static LiveState decodeStateJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty WC live state JSON");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length > MAX_STATE_JSON_BYTES) {
                throw new IllegalArgumentException("WC live state JSON exceeds 32 KiB");
            }
            Object raw = BoundedJson.decode(utf8, MAX_STATE_JSON_BYTES);
            Map<String, Object> obj = requireObjectWithKeys(raw, STATE_KEYS);
            int version = requireInt(obj, "version");
            UUID pair = requireUuid(obj, "pair");
            UUID epoch = requireUuid(obj, "epoch");
            long revision = requireLong(obj, "revision");
            long observedAt = requireLong(obj, "observedAt");
            boolean daemonReady = requireBool(obj, "daemonReady");
            boolean firstUnlocked = requireBool(obj, "firstUnlocked");
            List<String> reachable = requireStringList(obj, "reachableApps", MAX_ALLOWLIST);
            List<String> discovered = requireStringList(obj, "discoveredApps", MAX_DISCOVERED);
            List<TransferInfo> transfers = parseTransfers(obj.get("activeTransfers"));
            return new LiveState(
                    version, pair, epoch, revision, observedAt,
                    daemonReady, firstUnlocked, reachable, discovered, transfers);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    // --- Event JSON Encode / Decode (<= 128 KiB) ---

    static byte[] encodeEventUtf8(Event event) {
        Objects.requireNonNull(event, "Missing WC event");
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(event.version())
                .append(",\"pair\":");
        PizBufCodec.appendJsonString(sb, event.pair().toString());
        sb.append(",\"epoch\":");
        PizBufCodec.appendJsonString(sb, event.epoch().toString());
        sb.append(",\"eventId\":");
        PizBufCodec.appendJsonString(sb, event.eventId());
        sb.append(",\"communicationId\":");
        PizBufCodec.appendJsonString(sb, event.communicationId());
        sb.append(",\"channel\":");
        PizBufCodec.appendJsonString(sb, event.channel());
        if (event.requestId() != null) {
            sb.append(",\"requestId\":");
            PizBufCodec.appendJsonString(sb, event.requestId());
        }
        if (event.expectsReply() != null) {
            sb.append(",\"expectsReply\":").append(event.expectsReply().booleanValue());
        }
        if (event.dictionaryMessage() != null) {
            sb.append(",\"dictionaryMessage\":").append(event.dictionaryMessage().booleanValue());
        }
        if (event.payloadB64() != null) {
            sb.append(",\"payloadB64\":");
            PizBufCodec.appendJsonString(sb, event.payloadB64());
        }
        if (event.stagedFilePath() != null) {
            sb.append(",\"stagedFilePath\":");
            PizBufCodec.appendJsonString(sb, event.stagedFilePath());
        }
        if (event.stagedSha256() != null) {
            sb.append(",\"stagedSha256\":");
            PizBufCodec.appendJsonString(sb, event.stagedSha256());
        }
        if (event.fileName() != null) {
            sb.append(",\"fileName\":");
            PizBufCodec.appendJsonString(sb, event.fileName());
        }
        if (event.metadataB64() != null) {
            sb.append(",\"metadataB64\":");
            PizBufCodec.appendJsonString(sb, event.metadataB64());
        }
        if (event.reachable() != null) {
            sb.append(",\"reachable\":").append(event.reachable().booleanValue());
        }
        if (event.errorCode() != null) {
            sb.append(",\"errorCode\":").append(event.errorCode().intValue());
        }
        sb.append(",\"observedAt\":").append(event.observedAt());
        sb.append('}');
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_EVENT_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("WC event JSON exceeds 128 KiB");
        }
        return utf8;
    }

    static String encodeEventJson(Event event) {
        byte[] utf8 = encodeEventUtf8(event);
        try {
            return new String(utf8, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    static Event decodeEventJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty WC event JSON");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length > MAX_EVENT_JSON_BYTES) {
                throw new IllegalArgumentException("WC event JSON exceeds 128 KiB");
            }
            Object raw = BoundedJson.decode(utf8, MAX_EVENT_JSON_BYTES);
            Map<String, Object> obj = requireObjectWithKeys(raw, EVENT_KEYS);
            int version = requireInt(obj, "version");
            UUID pair = requireUuid(obj, "pair");
            UUID epoch = requireUuid(obj, "epoch");
            String eventId = requireString(obj, "eventId");
            String communicationId = requireString(obj, "communicationId");
            String channel = requireString(obj, "channel");
            String requestId = optionalString(obj, "requestId");
            Boolean expectsReply = optionalBool(obj, "expectsReply");
            Boolean dictionaryMessage = optionalBool(obj, "dictionaryMessage");
            String payloadB64 = optionalString(obj, "payloadB64");
            String stagedFilePath = optionalString(obj, "stagedFilePath");
            String stagedSha256 = optionalString(obj, "stagedSha256");
            String fileName = optionalString(obj, "fileName");
            String metadataB64 = optionalString(obj, "metadataB64");
            Boolean reachable = optionalBool(obj, "reachable");
            Integer errorCode = optionalInt(obj, "errorCode");
            long observedAt = requireLong(obj, "observedAt");
            return new Event(
                    version, pair, epoch, eventId, communicationId, channel,
                    requestId, expectsReply, dictionaryMessage, payloadB64,
                    stagedFilePath, stagedSha256, fileName, metadataB64,
                    reachable, errorCode, observedAt);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    // --- StagedCommand JSON Encode / Decode (<= 512 KiB) ---

    static byte[] encodeStagedCommandUtf8(StagedCommand cmd) {
        Objects.requireNonNull(cmd, "Missing WC staged command");
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(cmd.version())
                .append(",\"op\":");
        PizBufCodec.appendJsonString(sb, cmd.op());
        sb.append(",\"communicationId\":");
        PizBufCodec.appendJsonString(sb, cmd.communicationId());
        if (cmd.requestId() != null) {
            sb.append(",\"requestId\":");
            PizBufCodec.appendJsonString(sb, cmd.requestId());
        }
        if (cmd.expectsReply() != null) {
            sb.append(",\"expectsReply\":").append(cmd.expectsReply().booleanValue());
        }
        if (cmd.dictionaryMessage() != null) {
            sb.append(",\"dictionaryMessage\":").append(cmd.dictionaryMessage().booleanValue());
        }
        if (cmd.payloadB64() != null) {
            sb.append(",\"payloadB64\":");
            PizBufCodec.appendJsonString(sb, cmd.payloadB64());
        }
        if (cmd.metadataJson() != null) {
            sb.append(",\"metadataJson\":");
            PizBufCodec.appendJsonString(sb, cmd.metadataJson());
        }
        if (cmd.fileToken() != null) {
            sb.append(",\"fileToken\":");
            PizBufCodec.appendJsonString(sb, cmd.fileToken());
        }
        if (cmd.fileSha256() != null) {
            sb.append(",\"fileSha256\":");
            PizBufCodec.appendJsonString(sb, cmd.fileSha256());
        }
        if (cmd.fileName() != null) {
            sb.append(",\"fileName\":");
            PizBufCodec.appendJsonString(sb, cmd.fileName());
        }
        if (cmd.errorCode() != null) {
            sb.append(",\"errorCode\":").append(cmd.errorCode().intValue());
        }
        sb.append('}');
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_STAGED_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("WC staged command JSON exceeds 512 KiB");
        }
        return utf8;
    }

    static StagedCommand decodeStagedCommandUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_STAGED_JSON_BYTES) {
            throw new IllegalArgumentException("WC staged command bytes out of bounds");
        }
        Object raw = BoundedJson.decode(utf8, MAX_STAGED_JSON_BYTES);
        Map<String, Object> obj = requireObjectWithKeys(raw, STAGED_COMMAND_KEYS);
        int version = requireInt(obj, "version");
        String op = requireString(obj, "op");
        String communicationId = requireString(obj, "communicationId");
        String requestId = optionalString(obj, "requestId");
        Boolean expectsReply = optionalBool(obj, "expectsReply");
        Boolean dictionaryMessage = optionalBool(obj, "dictionaryMessage");
        String payloadB64 = optionalString(obj, "payloadB64");
        String metadataJson = optionalString(obj, "metadataJson");
        String fileToken = optionalString(obj, "fileToken");
        String fileSha256 = optionalString(obj, "fileSha256");
        String fileName = optionalString(obj, "fileName");
        Integer errorCode = optionalInt(obj, "errorCode");
        return new StagedCommand(
                version, op, communicationId, requestId, expectsReply,
                dictionaryMessage, payloadB64, metadataJson, fileToken,
                fileSha256, fileName, errorCode);
    }

    // --- Frozen Combined getWatchConnectivityState JSON (<= 64 KiB) ---

    static byte[] encodeCombinedStateUtf8(CombinedState state) {
        Objects.requireNonNull(state, "Missing combined WC state");
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"version\":").append(state.version())
                .append(",\"pair\":");
        PizBufCodec.appendJsonString(sb, state.pair().toString());
        if (state.epoch() != null) {
            sb.append(",\"epoch\":");
            PizBufCodec.appendJsonString(sb, state.epoch().toString());
        }
        sb.append(",\"revision\":").append(state.revision())
                .append(",\"observedAt\":").append(state.observedAt())
                .append(",\"daemonReady\":").append(state.daemonReady())
                .append(",\"firstUnlocked\":").append(state.firstUnlocked())
                .append(",\"reachableApps\":");
        appendStringArray(sb, state.reachableApps());
        sb.append(",\"discoveredApps\":");
        appendStringArray(sb, state.discoveredApps());
        sb.append(",\"activeTransfers\":");
        appendTransfersArray(sb, state.activeTransfers());
        sb.append(",\"bindings\":");
        appendBindingsArray(sb, state.bindings());
        sb.append(",\"pendingCallers\":");
        appendPendingCallersArray(sb, state.pendingCallers());
        if (state.endpoint() != null) {
            sb.append(",\"endpoint\":");
            PizBufCodec.appendJsonString(sb, state.endpoint());
        }
        sb.append('}');
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_COMBINED_STATE_JSON_BYTES) {
            Arrays.fill(utf8, (byte) 0);
            throw new IllegalArgumentException("Combined WC state JSON exceeds 64 KiB");
        }
        return utf8;
    }

    static CombinedState decodeCombinedStateUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_COMBINED_STATE_JSON_BYTES) {
            throw new IllegalArgumentException("Combined WC state bytes out of bounds");
        }
        Object raw = BoundedJson.decode(utf8, MAX_COMBINED_STATE_JSON_BYTES);
        Map<String, Object> obj = requireObjectWithKeys(raw, COMBINED_STATE_KEYS);
        int version = requireInt(obj, "version");
        UUID pair = requireUuid(obj, "pair");
        String epochText = optionalString(obj, "epoch");
        UUID epoch = epochText == null ? null : parseCanonicalUuid(epochText);
        long revision = requireLong(obj, "revision");
        long observedAt = requireLong(obj, "observedAt");
        boolean daemonReady = requireBool(obj, "daemonReady");
        boolean firstUnlocked = requireBool(obj, "firstUnlocked");
        List<String> reachable = requireStringList(obj, "reachableApps", MAX_ALLOWLIST);
        List<String> discovered = requireStringList(obj, "discoveredApps", MAX_DISCOVERED);
        List<TransferInfo> transfers = parseTransfers(obj.get("activeTransfers"));
        List<BindingInfo> bindings = parseBindings(obj.get("bindings"));
        List<PendingCallerInfo> pendingCallers = parsePendingCallers(obj.get("pendingCallers"));
        String endpoint = optionalString(obj, "endpoint");
        return new CombinedState(
                version, pair, epoch, revision, observedAt,
                daemonReady, firstUnlocked, reachable, discovered,
                transfers, bindings, pendingCallers, endpoint);
    }

    // --- Validation & JSON Helpers ---

    private static void appendStringArray(StringBuilder sb, List<String> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            PizBufCodec.appendJsonString(sb, items.get(i));
        }
        sb.append(']');
    }

    private static void appendTransfersArray(StringBuilder sb, List<TransferInfo> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            TransferInfo t = items.get(i);
            sb.append("{\"transferId\":");
            PizBufCodec.appendJsonString(sb, t.transferId());
            sb.append(",\"communicationId\":");
            PizBufCodec.appendJsonString(sb, t.communicationId());
            sb.append(",\"direction\":");
            PizBufCodec.appendJsonString(sb, t.direction());
            sb.append(",\"kind\":");
            PizBufCodec.appendJsonString(sb, t.kind());
            sb.append(",\"bytesTransferred\":").append(t.bytesTransferred())
                    .append(",\"totalBytes\":").append(t.totalBytes()).append('}');
        }
        sb.append(']');
    }

    private static void appendBindingsArray(StringBuilder sb, List<BindingInfo> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            BindingInfo b = items.get(i);
            sb.append("{\"bindingId\":");
            PizBufCodec.appendJsonString(sb, b.bindingId());
            sb.append(",\"watchAppBundleId\":");
            PizBufCodec.appendJsonString(sb, b.watchAppBundleId());
            if (b.displayName() != null) {
                sb.append(",\"displayName\":");
                PizBufCodec.appendJsonString(sb, b.displayName());
            }
            if (b.androidPackage() != null) {
                sb.append(",\"androidPackage\":");
                PizBufCodec.appendJsonString(sb, b.androidPackage());
            }
            if (b.certSha256() != null) {
                sb.append(",\"certSha256\":");
                PizBufCodec.appendJsonString(sb, b.certSha256());
            }
            if (b.pluginName() != null) {
                sb.append(",\"pluginName\":");
                PizBufCodec.appendJsonString(sb, b.pluginName());
            }
            sb.append(",\"createdAtMs\":").append(b.createdAtMs())
                    .append(",\"connectedClients\":").append(b.connectedClients()).append('}');
        }
        sb.append(']');
    }

    private static void appendPendingCallersArray(StringBuilder sb, List<PendingCallerInfo> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            PendingCallerInfo p = items.get(i);
            sb.append("{\"androidPackage\":");
            PizBufCodec.appendJsonString(sb, p.androidPackage());
            sb.append(",\"certSha256\":");
            PizBufCodec.appendJsonString(sb, p.certSha256());
            if (p.requestedWatchAppBundleId() != null) {
                sb.append(",\"requestedWatchAppBundleId\":");
                PizBufCodec.appendJsonString(sb, p.requestedWatchAppBundleId());
            }
            sb.append(",\"firstSeenAtMs\":").append(p.firstSeenAtMs())
                    .append(",\"lastSeenAtMs\":").append(p.lastSeenAtMs()).append('}');
        }
        sb.append(']');
    }

    private static List<TransferInfo> parseTransfers(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_TRANSFERS) {
            throw new IllegalArgumentException("Invalid activeTransfers array");
        }
        List<TransferInfo> out = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<String, Object> obj = requireObjectWithKeys(item, TRANSFER_KEYS);
            out.add(new TransferInfo(
                    requireString(obj, "transferId"),
                    requireString(obj, "communicationId"),
                    requireString(obj, "direction"),
                    requireString(obj, "kind"),
                    requireLong(obj, "bytesTransferred"),
                    requireLong(obj, "totalBytes")));
        }
        return out;
    }

    private static List<BindingInfo> parseBindings(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_ALLOWLIST) {
            throw new IllegalArgumentException("Invalid bindings array");
        }
        List<BindingInfo> out = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<String, Object> obj = requireObjectWithKeys(item, BINDING_KEYS);
            out.add(new BindingInfo(
                    requireString(obj, "bindingId"),
                    requireString(obj, "watchAppBundleId"),
                    optionalString(obj, "displayName"),
                    optionalString(obj, "androidPackage"),
                    optionalString(obj, "certSha256"),
                    optionalString(obj, "pluginName"),
                    requireLong(obj, "createdAtMs"),
                    requireInt(obj, "connectedClients")));
        }
        return out;
    }

    private static List<PendingCallerInfo> parsePendingCallers(Object raw) {
        if (!(raw instanceof List<?> list) || list.size() > MAX_PENDING_CALLERS) {
            throw new IllegalArgumentException("Invalid pendingCallers array");
        }
        List<PendingCallerInfo> out = new ArrayList<>(list.size());
        for (Object item : list) {
            Map<String, Object> obj = requireObjectWithKeys(item, PENDING_CALLER_KEYS);
            out.add(new PendingCallerInfo(
                    requireString(obj, "androidPackage"),
                    requireString(obj, "certSha256"),
                    optionalString(obj, "requestedWatchAppBundleId"),
                    requireLong(obj, "firstSeenAtMs"),
                    requireLong(obj, "lastSeenAtMs")));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObjectWithKeys(Object raw, Set<String> allowedKeys) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        for (Object key : map.keySet()) {
            if (!(key instanceof String s) || !allowedKeys.contains(s)) {
                throw new IllegalArgumentException("Unknown JSON key in WC payload");
            }
        }
        return (Map<String, Object>) map;
    }

    private static String requireString(Map<String, Object> obj, String key) {
        Object val = obj.get(key);
        if (!(val instanceof String s) || hasControlChar(s)) {
            throw new IllegalArgumentException("Missing or invalid string field: " + key);
        }
        return s;
    }

    private static String optionalString(Map<String, Object> obj, String key) {
        if (!obj.containsKey(key) || obj.get(key) == null) {
            return null;
        }
        return requireString(obj, key);
    }

    private static boolean requireBool(Map<String, Object> obj, String key) {
        Object val = obj.get(key);
        if (!(val instanceof Boolean b)) {
            throw new IllegalArgumentException("Missing or invalid boolean field: " + key);
        }
        return b;
    }

    private static Boolean optionalBool(Map<String, Object> obj, String key) {
        if (!obj.containsKey(key) || obj.get(key) == null) {
            return null;
        }
        return requireBool(obj, key);
    }

    private static int requireInt(Map<String, Object> obj, String key) {
        long v = requireLong(obj, key);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer out of range: " + key);
        }
        return (int) v;
    }

    private static Integer optionalInt(Map<String, Object> obj, String key) {
        if (!obj.containsKey(key) || obj.get(key) == null) {
            return null;
        }
        return requireInt(obj, key);
    }

    private static long requireLong(Map<String, Object> obj, String key) {
        Object val = obj.get(key);
        if (!(val instanceof Number n)) {
            throw new IllegalArgumentException("Missing or invalid numeric field: " + key);
        }
        double d = n.doubleValue();
        if (!Double.isFinite(d) || d != Math.rint(d)
                || d < -MAX_SAFE_JSON_INT || d > MAX_SAFE_JSON_INT) {
            throw new IllegalArgumentException("Non-integral or out-of-range integer field: " + key);
        }
        return (long) d;
    }

    private static UUID requireUuid(Map<String, Object> obj, String key) {
        return parseCanonicalUuid(requireString(obj, key));
    }

    private static List<String> requireStringList(Map<String, Object> obj, String key, int maxSize) {
        Object val = obj.get(key);
        if (!(val instanceof List<?> list) || list.size() > maxSize) {
            throw new IllegalArgumentException("Invalid string array field: " + key);
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String s) || hasControlChar(s)) {
                throw new IllegalArgumentException("Invalid string array element in " + key);
            }
            out.add(s);
        }
        return out;
    }

    private static List<String> validateSubServiceList(List<String> items, int maxSize) {
        if (items == null) {
            return List.of();
        }
        if (items.size() > maxSize) {
            throw new IllegalArgumentException("SubService list exceeds limit");
        }
        List<String> clean = new ArrayList<>(items.size());
        for (String item : items) {
            if (!IdsApplicationRoute.isValidWatchConnectivitySubService(item)) {
                throw new IllegalArgumentException("Invalid subService in WC list");
            }
            clean.add(item);
        }
        return List.copyOf(clean);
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

    static UUID parseCanonicalUuid(String value) {
        if (!isCanonicalUuid(value)) {
            throw new IllegalArgumentException("Invalid canonical UUID");
        }
        return UUID.fromString(value);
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

    static boolean isValidPackageName(String pkg) {
        return pkg != null
                && !pkg.isEmpty()
                && pkg.length() <= 180
                && pkg.matches("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$");
    }

    static boolean isSafeRelativeResourcePath(String path) {
        if (path == null || path.isEmpty() || path.length() > 240
                || path.startsWith("/") || path.endsWith("/")
                || path.contains("\\") || hasControlChar(path)
                || !path.matches("^[A-Za-z0-9._+/\\-]{1,240}$")) {
            return false;
        }
        String[] segments = path.split("/", -1);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg) || seg.contains("..")) {
                return false;
            }
        }
        return true;
    }

    static boolean isSafeFileName(String name) {
        return name != null
                && !name.isEmpty()
                && name.length() <= 180
                && !".".equals(name)
                && !name.contains("..")
                && !name.contains("/")
                && !name.contains("\\")
                && !hasControlChar(name)
                && name.matches("^[A-Za-z0-9._+\\-]{1,180}$");
    }

    static boolean isSafeToken(String token, int maxLen) {
        return token != null
                && !token.isEmpty()
                && token.length() <= maxLen
                && !hasControlChar(token);
    }

    static String sanitizeDisplayString(String value, int maxChars) {
        if (value == null) {
            return null;
        }
        if (hasControlChar(value)) {
            throw new IllegalArgumentException("Invalid display string");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxChars) {
            throw new IllegalArgumentException("Invalid display string");
        }
        return trimmed;
    }

    static boolean hasControlChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) {
                return true;
            }
        }
        return false;
    }

    private static void validateBase64Length(String b64, int maxRawBytes) {
        if (b64.isEmpty()) {
            return;
        }
        int maxB64 = ((maxRawBytes + 2) / 3) * 4;
        if (b64.length() > maxB64) {
            throw new IllegalArgumentException("Base64 field exceeds size budget");
        }
        for (int i = 0; i < b64.length(); i++) {
            char c = b64.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '+' || c == '/' || c == '=';
            if (!ok) {
                throw new IllegalArgumentException("Invalid base64 character");
            }
        }
    }
}
