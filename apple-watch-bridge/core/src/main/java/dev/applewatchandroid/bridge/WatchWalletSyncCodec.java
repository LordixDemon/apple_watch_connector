package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Binary-verified {@code watchOS 26.2 (23S303)} {@code NanoPassKit} ({@code NPKPassSyncService}
 * Types {@code 40, 41, 42, 43, 44} and {@code passbook.provisioning} Type {@code 109}) protobuf
 * wire codec facade, operational command helpers, and Phase A5 §1.4A–B JSON IPC models.
 *
 * <p>Protobuf wire encoding/decoding lives in {@link WatchWalletSyncProtoCodec}; JSON serialization
 * and readiness snapshot merging live in {@link WatchWalletSyncJsonCodec}. Strictly Android API 33
 * compatible. Never logs or serializes pass PII ({@code serialNumber}, {@code authenticationToken},
 * barcode/NFC payloads) into IPC JSON snapshots.</p>
 */
final class WatchWalletSyncCodec {
    // -------------------------------------------------------------------------
    // Binary-verified NPKPassSyncService & Provisioning protobuf types
    // -------------------------------------------------------------------------
    static final int TYPE_CATALOG_CHANGED = 7;
    static final int TYPE_PASS_SETTINGS_CHANGED = 31;
    static final int TYPE_PASS_SYNC_STATE_CHANGE = 40;
    static final int TYPE_PASS_SYNC_STATE_CHANGE_PROCESSED = 41;
    static final int TYPE_PASS_SYNC_RECONCILED_STATE_UNRECOGNIZED = 42;
    static final int TYPE_PASS_SYNC_PROPOSED_RECONCILED_STATE = 43;
    static final int TYPE_PASS_SYNC_RECONCILED_STATE_ACCEPTED = 44;
    static final int TYPE_ASSOCIATED_DATA_REQUEST = 45;
    static final int TYPE_REMOTE_PASSCODE_STATE = 109;

    static final int CHANGE_TYPE_ADD = 0;
    static final int CHANGE_TYPE_UPDATE = 1;
    static final int CHANGE_TYPE_REMOVE = 2;

    // -------------------------------------------------------------------------
    // IPC prefixes, schema version & bounds (Frozen §1.4A–B)
    // -------------------------------------------------------------------------
    static final int SCHEMA_VERSION = 1;
    static final String BRIDGE_WALLET_PREFIX = "BRIDGE_WATCH_WALLET_V1:";
    static final String DESKTOP_WALLET_PREFIX = "DESKTOP_WATCH_WALLET_V1:";
    static final String BRIDGE_READINESS_PREFIX = "BRIDGE_WATCH_READINESS_V1:";
    static final String DESKTOP_READINESS_PREFIX = "DESKTOP_WATCH_READINESS_V1:";

    static final int MAX_WALLET_JSON_BYTES = 128 * 1024;
    static final int MAX_READINESS_JSON_BYTES = 16 * 1024;
    static final int MAX_JSON_NODES = 16_384;
    static final int MAX_PASSES = 128;
    static final int MAX_SYNC_STATE_VERSION = 16;
    static final int MAX_SYNC_STATE_ITEMS = 512;

    static final String COMMAND_SYNC = "WATCH_WALLET_SYNC";
    static final String COMMAND_ADD_PREFIX = "WATCH_WALLET_ADD:";
    static final String COMMAND_REMOVE_PREFIX = "WATCH_WALLET_REMOVE:";
    static final String COMMAND_READINESS_REFRESH = "WATCH_READINESS_REFRESH";

    static final String PASSCODE_SOURCE_PASSBOOK_PROVISIONING = "passbook_provisioning";
    static final String PASSCODE_SOURCE_CONTINUITY_AUTH = "continuity_auth";
    static final String PASSCODE_SOURCE_NONE = "none";

    static final String SOURCE_COMPANION = "companion";
    static final String SOURCE_WATCH = "watch";

    private static final int MAX_ERROR_CODE_CHARS = 64;

    private static final Set<String> VALID_PASS_STYLES = Set.of(
            "boardingPass", "coupon", "eventTicket", "storeCard", "generic");
    private static final Set<String> VALID_PASS_SOURCES = Set.of(SOURCE_COMPANION, SOURCE_WATCH);
    private static final Set<String> VALID_PASSCODE_SOURCES = Set.of(
            PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
            PASSCODE_SOURCE_CONTINUITY_AUTH,
            PASSCODE_SOURCE_NONE);

    private WatchWalletSyncCodec() {
    }

    enum SyncPhase {
        IDLE,
        RECONCILING,
        PUSHING,
        REMOVING,
        SYNCED,
        ERROR
    }

    // -------------------------------------------------------------------------
    // Command Helpers
    // -------------------------------------------------------------------------

    record StagedPassCommand(String tokenUuid, String sha256Hex) {
        StagedPassCommand {
            if (!BridgeCodecSupport.isLowercaseCanonicalUuid(tokenUuid)) {
                throw new IllegalArgumentException("Invalid staged wallet pass token UUID");
            }
            if (!BridgeCodecSupport.isLowercaseSha256Hex(sha256Hex)) {
                throw new IllegalArgumentException("Invalid staged wallet pass SHA-256 hex");
            }
        }

        @Override
        public String toString() {
            return "StagedPassCommand[redacted]";
        }
    }

    static boolean isValidCanonicalUniqueId(String value) {
        return WatchWalletPassPackage.isValidCanonicalUniqueId(value);
    }

    static boolean isSafeWireUniqueId(String value) {
        if (value == null || value.isEmpty() || value.length() > 128) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    static boolean isCommand(String line) {
        if (line == null || line.isEmpty()) {
            return false;
        }
        if (COMMAND_SYNC.equals(line) || COMMAND_READINESS_REFRESH.equals(line)) {
            return true;
        }
        if (line.startsWith(COMMAND_ADD_PREFIX)) {
            try {
                parseAddCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        if (line.startsWith(COMMAND_REMOVE_PREFIX)) {
            try {
                parseRemoveCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return false;
    }

    static String addCommand(String tokenUuid, String sha256Hex) {
        StagedPassCommand checked = new StagedPassCommand(tokenUuid, sha256Hex);
        return COMMAND_ADD_PREFIX + checked.tokenUuid() + ":" + checked.sha256Hex();
    }

    static String removeCommand(String uniqueId) {
        if (!isValidCanonicalUniqueId(uniqueId)) {
            throw new IllegalArgumentException("Invalid canonical Wallet pass uniqueId");
        }
        return COMMAND_REMOVE_PREFIX + uniqueId;
    }

    static StagedPassCommand parseAddCommand(String line) {
        if (line == null || !line.startsWith(COMMAND_ADD_PREFIX)) {
            throw new IllegalArgumentException("Not a WATCH_WALLET_ADD command");
        }
        String rest = line.substring(COMMAND_ADD_PREFIX.length());
        int colon = rest.indexOf(':');
        if (colon != 36 || rest.indexOf(':', colon + 1) >= 0) {
            throw new IllegalArgumentException("Malformed WATCH_WALLET_ADD command");
        }
        return new StagedPassCommand(rest.substring(0, colon), rest.substring(colon + 1));
    }

    static String parseRemoveCommand(String line) {
        if (line == null || !line.startsWith(COMMAND_REMOVE_PREFIX)) {
            throw new IllegalArgumentException("Not a WATCH_WALLET_REMOVE command");
        }
        String uniqueId = line.substring(COMMAND_REMOVE_PREFIX.length());
        if (!isValidCanonicalUniqueId(uniqueId)) {
            throw new IllegalArgumentException("Invalid WATCH_WALLET_REMOVE uniqueId");
        }
        return uniqueId;
    }

    // -------------------------------------------------------------------------
    // Wire Protobuf Models
    // -------------------------------------------------------------------------

    record ManifestEntry(String relativePath, String fileHash) {
        ManifestEntry {
            if (relativePath == null || relativePath.isEmpty() || relativePath.length() > 1024
                    || BridgeCodecSupport.hasControlChar(relativePath)) {
                throw new IllegalArgumentException("Invalid manifest relativePath");
            }
            if (fileHash == null || fileHash.isEmpty() || fileHash.length() > 128
                    || BridgeCodecSupport.hasControlChar(fileHash)) {
                throw new IllegalArgumentException("Invalid manifest fileHash");
            }
        }
    }

    static final class PassSyncStateItem implements AutoCloseable {
        private final String passTypeIdentifier;
        private final byte[] serialNumberUtf8;
        private final Integer sequenceCounter;
        private final byte[] manifestHash;
        private final List<ManifestEntry> manifestEntries;
        private boolean destroyed;

        PassSyncStateItem(
                String passTypeIdentifier,
                byte[] serialNumberUtf8,
                Integer sequenceCounter,
                byte[] manifestHash,
                List<ManifestEntry> manifestEntries) {
            if (passTypeIdentifier == null || passTypeIdentifier.isEmpty()
                    || passTypeIdentifier.length() > 256
                    || BridgeCodecSupport.hasControlChar(passTypeIdentifier)) {
                throw new IllegalArgumentException("Invalid passTypeIdentifier");
            }
            if (serialNumberUtf8 == null || serialNumberUtf8.length == 0 || serialNumberUtf8.length > 512) {
                throw new IllegalArgumentException("Invalid serialNumberUtf8");
            }
            if (sequenceCounter != null && sequenceCounter < 0) {
                throw new IllegalArgumentException("Negative sequenceCounter");
            }
            if (manifestHash == null || manifestHash.length != 20) {
                throw new IllegalArgumentException("manifestHash must be 20 bytes");
            }
            this.passTypeIdentifier = passTypeIdentifier;
            this.serialNumberUtf8 = serialNumberUtf8.clone();
            this.sequenceCounter = sequenceCounter;
            this.manifestHash = manifestHash.clone();
            this.manifestEntries = manifestEntries == null
                    ? List.of()
                    : List.copyOf(manifestEntries);
        }

        String passTypeIdentifier() {
            return passTypeIdentifier;
        }

        byte[] serialNumberUtf8() {
            requireOpen();
            return serialNumberUtf8.clone();
        }

        Integer sequenceCounter() {
            return sequenceCounter;
        }

        byte[] manifestHash() {
            requireOpen();
            return manifestHash.clone();
        }

        List<ManifestEntry> manifestEntries() {
            return manifestEntries;
        }

        String computeUniqueId() {
            requireOpen();
            return WatchWalletPassPackage.computeUniqueId(passTypeIdentifier, serialNumberUtf8);
        }

        PassSyncStateItem copy() {
            requireOpen();
            return new PassSyncStateItem(
                    passTypeIdentifier, serialNumberUtf8, sequenceCounter, manifestHash, manifestEntries);
        }

        boolean isDestroyed() {
            return destroyed;
        }

        @Override
        public void close() {
            destroyed = true;
            Arrays.fill(serialNumberUtf8, (byte) 0);
            Arrays.fill(manifestHash, (byte) 0);
        }

        private void requireOpen() {
            if (destroyed) {
                throw new IllegalStateException("PassSyncStateItem is closed");
            }
        }

        @Override
        public String toString() {
            return "PassSyncStateItem[values withheld]";
        }
    }

    static final class PassSyncState implements AutoCloseable {
        private final List<PassSyncStateItem> items;
        private final Integer version;

        PassSyncState(List<PassSyncStateItem> items, Integer version) {
            if (version != null && version < 0) {
                throw new IllegalArgumentException("Negative syncState version");
            }
            List<PassSyncStateItem> copied = new ArrayList<>();
            if (items != null) {
                if (items.size() > MAX_SYNC_STATE_ITEMS) {
                    throw new IllegalArgumentException("PassSyncState exceeds max item count");
                }
                for (PassSyncStateItem item : items) {
                    if (item != null) {
                        copied.add(item.copy());
                    }
                }
            }
            this.items = Collections.unmodifiableList(copied);
            this.version = version;
        }

        List<PassSyncStateItem> items() {
            return items;
        }

        Integer version() {
            return version;
        }

        @Override
        public void close() {
            for (PassSyncStateItem item : items) {
                item.close();
            }
        }
    }

    static final class PassSyncStateChange implements AutoCloseable {
        final UUID changeUuid;
        private final byte[] lastKnownReconciledHash;
        final Integer lastKnownReconciledHashVersion;
        final int changeType;
        final String uniqueId;
        final PassSyncStateItem syncStateItem;
        private final byte[] passData;
        final Integer passSegmentIndex;
        final Integer passSegmentTotal;
        private final byte[] baseManifestHashForPartialUpdate;

        PassSyncStateChange(
                UUID changeUuid,
                byte[] lastKnownReconciledHash,
                Integer lastKnownReconciledHashVersion,
                int changeType,
                String uniqueId,
                PassSyncStateItem syncStateItem,
                byte[] passData,
                Integer passSegmentIndex,
                Integer passSegmentTotal,
                byte[] baseManifestHashForPartialUpdate) {
            this.changeUuid = Objects.requireNonNull(changeUuid, "Missing changeUuid");
            if (lastKnownReconciledHash != null && lastKnownReconciledHash.length != 32) {
                throw new IllegalArgumentException("lastKnownReconciledHash must be 32 bytes when present");
            }
            if (changeType < CHANGE_TYPE_ADD || changeType > CHANGE_TYPE_REMOVE) {
                throw new IllegalArgumentException("Invalid changeType: " + changeType);
            }
            if (!isSafeWireUniqueId(uniqueId)) {
                throw new IllegalArgumentException("Invalid uniqueId in PassSyncStateChange");
            }
            if (passSegmentIndex != null && passSegmentIndex < 0) {
                throw new IllegalArgumentException("Negative passSegmentIndex");
            }
            if (passSegmentTotal != null && passSegmentTotal <= 0) {
                throw new IllegalArgumentException("Invalid passSegmentTotal");
            }
            this.lastKnownReconciledHash = lastKnownReconciledHash == null ? null : lastKnownReconciledHash.clone();
            this.lastKnownReconciledHashVersion = lastKnownReconciledHashVersion;
            this.changeType = changeType;
            this.uniqueId = uniqueId;
            this.syncStateItem = syncStateItem == null ? null : syncStateItem.copy();
            this.passData = passData == null ? null : passData.clone();
            this.passSegmentIndex = passSegmentIndex;
            this.passSegmentTotal = passSegmentTotal;
            this.baseManifestHashForPartialUpdate =
                    baseManifestHashForPartialUpdate == null ? null : baseManifestHashForPartialUpdate.clone();
        }

        byte[] lastKnownReconciledHash() {
            return lastKnownReconciledHash == null ? null : lastKnownReconciledHash.clone();
        }

        byte[] passData() {
            return passData == null ? null : passData.clone();
        }

        byte[] baseManifestHashForPartialUpdate() {
            return baseManifestHashForPartialUpdate == null ? null : baseManifestHashForPartialUpdate.clone();
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(lastKnownReconciledHash);
            if (syncStateItem != null) {
                syncStateItem.close();
            }
            BridgeCodecSupport.wipe(passData);
            BridgeCodecSupport.wipe(baseManifestHashForPartialUpdate);
        }
    }

    record PassSyncStateChangeProcessed(
            UUID acceptedChangeUuid,
            boolean changeAccepted,
            boolean fullPassRequired) {
        PassSyncStateChangeProcessed {
            Objects.requireNonNull(acceptedChangeUuid, "Missing acceptedChangeUuid");
        }
    }

    static final class PassSyncReconciledStateUnrecognized implements AutoCloseable {
        private final byte[] unrecognizedReconciledStateHash;
        final PassSyncState libraryPassSyncState;
        final Integer unrecognizedReconciledStateVersion;

        PassSyncReconciledStateUnrecognized(
                byte[] unrecognizedReconciledStateHash,
                PassSyncState libraryPassSyncState,
                Integer unrecognizedReconciledStateVersion) {
            this.unrecognizedReconciledStateHash =
                    unrecognizedReconciledStateHash == null ? null : unrecognizedReconciledStateHash.clone();
            this.libraryPassSyncState = libraryPassSyncState;
            this.unrecognizedReconciledStateVersion = unrecognizedReconciledStateVersion;
        }

        byte[] unrecognizedReconciledStateHash() {
            return unrecognizedReconciledStateHash == null ? null : unrecognizedReconciledStateHash.clone();
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(unrecognizedReconciledStateHash);
            if (libraryPassSyncState != null) {
                libraryPassSyncState.close();
            }
        }
    }

    static final class PassSyncProposedReconciledState implements AutoCloseable {
        final PassSyncState proposedReconciledState;

        PassSyncProposedReconciledState(PassSyncState proposedReconciledState) {
            this.proposedReconciledState = proposedReconciledState;
        }

        @Override
        public void close() {
            if (proposedReconciledState != null) {
                proposedReconciledState.close();
            }
        }
    }

    static final class PassSyncReconciledStateAccepted implements AutoCloseable {
        private final byte[] reconciledStateHash;

        PassSyncReconciledStateAccepted(byte[] reconciledStateHash) {
            if (reconciledStateHash != null && reconciledStateHash.length != 0 && reconciledStateHash.length != 32) {
                throw new IllegalArgumentException("reconciledStateHash must be empty or 32 bytes");
            }
            this.reconciledStateHash = (reconciledStateHash == null || reconciledStateHash.length == 0)
                    ? null : reconciledStateHash.clone();
        }

        byte[] reconciledStateHash() {
            return reconciledStateHash == null ? null : reconciledStateHash.clone();
        }

        @Override
        public void close() {
            BridgeCodecSupport.wipe(reconciledStateHash);
        }
    }

    record RemoteDevicePasscodeStateResponse(
            boolean hasPasscodeSet,
            boolean isPasscodeLocked,
            boolean hasErrorData) {
    }

    // -------------------------------------------------------------------------
    // Protobuf Wire Codec Facade (delegates to WatchWalletSyncProtoCodec)
    // -------------------------------------------------------------------------

    static byte[] computeSyncStateHash(Map<String, byte[]> manifestHashesByUniqueId) {
        return WatchWalletSyncProtoCodec.computeSyncStateHash(manifestHashesByUniqueId);
    }

    static byte[] uuidToBytes(UUID uuid) {
        return WatchWalletSyncProtoCodec.uuidToBytes(uuid);
    }

    static UUID bytesToUuid(byte[] bytes) {
        return WatchWalletSyncProtoCodec.bytesToUuid(bytes);
    }

    static byte[] encodePassSyncStateChange(PassSyncStateChange msg) {
        return WatchWalletSyncProtoCodec.encodePassSyncStateChange(msg);
    }

    static byte[] encodePassSyncStateChangeProcessed(PassSyncStateChangeProcessed msg) {
        return WatchWalletSyncProtoCodec.encodePassSyncStateChangeProcessed(msg);
    }

    static byte[] encodePassSyncReconciledStateUnrecognized(PassSyncReconciledStateUnrecognized msg) {
        return WatchWalletSyncProtoCodec.encodePassSyncReconciledStateUnrecognized(msg);
    }

    static byte[] encodePassSyncProposedReconciledState(PassSyncProposedReconciledState msg) {
        return WatchWalletSyncProtoCodec.encodePassSyncProposedReconciledState(msg);
    }

    static byte[] encodePassSyncReconciledStateAccepted(PassSyncReconciledStateAccepted msg) {
        return WatchWalletSyncProtoCodec.encodePassSyncReconciledStateAccepted(msg);
    }

    static byte[] encodeRemotePasscodeStateResponse(RemoteDevicePasscodeStateResponse msg) {
        return WatchWalletSyncProtoCodec.encodeRemotePasscodeStateResponse(msg);
    }

    static byte[] encodePassSyncState(PassSyncState state) {
        return WatchWalletSyncProtoCodec.encodePassSyncState(state);
    }

    static byte[] encodePassSyncStateItem(PassSyncStateItem item) {
        return WatchWalletSyncProtoCodec.encodePassSyncStateItem(item);
    }

    static PassSyncStateChange decodePassSyncStateChange(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodePassSyncStateChange(payload);
    }

    static PassSyncStateChangeProcessed decodePassSyncStateChangeProcessed(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodePassSyncStateChangeProcessed(payload);
    }

    static PassSyncReconciledStateUnrecognized decodePassSyncReconciledStateUnrecognized(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodePassSyncReconciledStateUnrecognized(payload);
    }

    static PassSyncProposedReconciledState decodePassSyncProposedReconciledState(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodePassSyncProposedReconciledState(payload);
    }

    static PassSyncReconciledStateAccepted decodePassSyncReconciledStateAccepted(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodePassSyncReconciledStateAccepted(payload);
    }

    static RemoteDevicePasscodeStateResponse decodeRemotePasscodeStateResponse(byte[] payload) {
        return WatchWalletSyncProtoCodec.decodeRemotePasscodeStateResponse(payload);
    }

    // -------------------------------------------------------------------------
    // Frozen §1.4A Wallet & §1.4B Readiness IPC JSON Models & Facades
    // -------------------------------------------------------------------------

    record PassItem(
            String uniqueId,
            String passTypeIdentifier,
            String organizationName,
            String description,
            String logoText,
            String passStyle,
            String expirationDate,
            boolean hasBarcode,
            boolean hasNfc,
            long fileSizeBytes,
            String source) {
        PassItem {
            if (!isValidCanonicalUniqueId(uniqueId)) {
                throw new IllegalArgumentException("Invalid PassItem uniqueId");
            }
            if (passTypeIdentifier == null || passTypeIdentifier.isEmpty() || passTypeIdentifier.length() > 180
                    || BridgeCodecSupport.hasControlChar(passTypeIdentifier)) {
                throw new IllegalArgumentException("Invalid PassItem passTypeIdentifier");
            }
            String cleanOrg = AppSyncConduitCodec.sanitizeOptional(organizationName, 160);
            if (cleanOrg == null) {
                throw new IllegalArgumentException("Missing PassItem organizationName");
            }
            organizationName = cleanOrg;
            String cleanDesc = AppSyncConduitCodec.sanitizeOptional(description, 256);
            if (cleanDesc == null) {
                throw new IllegalArgumentException("Missing PassItem description");
            }
            description = cleanDesc;
            logoText = AppSyncConduitCodec.sanitizeOptional(logoText, 160);
            if (passStyle == null || !VALID_PASS_STYLES.contains(passStyle)) {
                throw new IllegalArgumentException("Invalid PassItem passStyle");
            }
            expirationDate = AppSyncConduitCodec.sanitizeOptional(expirationDate, 64);
            if (fileSizeBytes < 0L || fileSizeBytes > WatchWalletPassPackage.MAX_PKPASS_BYTES) {
                throw new IllegalArgumentException("Invalid PassItem fileSizeBytes");
            }
            if (source == null || !VALID_PASS_SOURCES.contains(source)) {
                throw new IllegalArgumentException("Invalid PassItem source");
            }
        }

        @Override
        public String toString() {
            return "PassItem[style=" + passStyle + ", source=" + source + ", bytes=" + fileSizeBytes + "]";
        }
    }

    record WalletSnapshot(
            int schemaVersion,
            UUID pair,
            UUID epoch,
            long revision,
            long updatedAtMs,
            SyncPhase syncPhase,
            boolean reconciled,
            int syncStateVersion,
            int passCount,
            String lastErrorCode,
            String activeTransferUniqueId,
            int activeTransferProgressPct,
            List<PassItem> passes) {
        WalletSnapshot {
            if (schemaVersion != SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported WalletSnapshot schemaVersion");
            }
            Objects.requireNonNull(pair, "Missing pair");
            Objects.requireNonNull(epoch, "Missing epoch");
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid WalletSnapshot revision");
            }
            BridgeCodecSupport.requireValidEpochMs(updatedAtMs, "WalletSnapshot updatedAtMs");
            Objects.requireNonNull(syncPhase, "Missing syncPhase");
            if (syncStateVersion < 0 || syncStateVersion > MAX_SYNC_STATE_VERSION) {
                throw new IllegalArgumentException("Invalid syncStateVersion");
            }
            Objects.requireNonNull(passes, "Missing passes");
            if (passes.size() > MAX_PASSES) {
                throw new IllegalArgumentException("Wallet passes exceed MAX_PASSES");
            }
            passes = List.copyOf(passes);
            if (passCount != passes.size()) {
                throw new IllegalArgumentException("WalletSnapshot passCount mismatch");
            }
            lastErrorCode = sanitizeOptionalErrorCode(lastErrorCode);
            if (activeTransferUniqueId != null && !isValidCanonicalUniqueId(activeTransferUniqueId)) {
                throw new IllegalArgumentException("Invalid activeTransferUniqueId");
            }
            if (activeTransferProgressPct < 0 || activeTransferProgressPct > 100) {
                throw new IllegalArgumentException("activeTransferProgressPct out of range");
            }
        }

        @Override
        public String toString() {
            return "WalletSnapshot[rev=" + revision
                    + ", phase=" + syncPhase
                    + ", reconciled=" + reconciled
                    + ", passes=" + passCount + "]";
        }
    }

    record ReadinessSnapshot(
            int schemaVersion,
            UUID pair,
            UUID epoch,
            long revision,
            long updatedAtMs,
            boolean passcodeKnown,
            Boolean hasPasscodeSet,
            Boolean isPasscodeLocked,
            Boolean unlockWithPhoneEnabled,
            String passcodeSource,
            boolean internetRelayEnabled,
            boolean internetRelayLegacyS3,
            boolean proxyAnnouncementAcknowledged,
            int activeRelayFlows,
            long totalRelayFlowsConnected,
            long totalRelayFlowsFailed,
            boolean socksProxyConfigured,
            int socksProxyHostRulesCount,
            long lastProbeAtMs,
            Boolean applePayEndpointReachable,
            Boolean apnsEndpointReachable,
            Boolean appStoreBagReachable,
            Boolean appStoreCdnReachable,
            boolean probeViaSocksProxy,
            String lastProbeErrorCode) {
        ReadinessSnapshot {
            if (schemaVersion != SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported ReadinessSnapshot schemaVersion");
            }
            if ((pair == null) != (epoch == null)) {
                throw new IllegalArgumentException(
                        "ReadinessSnapshot pair and epoch must be both present or both null");
            }
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT) {
                throw new IllegalArgumentException("Invalid ReadinessSnapshot revision");
            }
            BridgeCodecSupport.requireValidEpochMs(updatedAtMs, "ReadinessSnapshot updatedAtMs");
            BridgeCodecSupport.requireValidEpochMs(lastProbeAtMs, "ReadinessSnapshot lastProbeAtMs");
            if (passcodeSource == null || !VALID_PASSCODE_SOURCES.contains(passcodeSource)) {
                throw new IllegalArgumentException("Invalid passcodeSource");
            }
            if (!passcodeKnown) {
                hasPasscodeSet = null;
                isPasscodeLocked = null;
                unlockWithPhoneEnabled = null;
                passcodeSource = PASSCODE_SOURCE_NONE;
            }
            if (activeRelayFlows < 0
                    || totalRelayFlowsConnected < 0L
                    || totalRelayFlowsConnected > BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || totalRelayFlowsFailed < 0L
                    || totalRelayFlowsFailed > BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || socksProxyHostRulesCount < 0) {
                throw new IllegalArgumentException("Negative relay telemetry counters");
            }
            if (lastProbeAtMs == 0L) {
                applePayEndpointReachable = null;
                apnsEndpointReachable = null;
                appStoreBagReachable = null;
                appStoreCdnReachable = null;
                probeViaSocksProxy = false;
            }
            lastProbeErrorCode = sanitizeOptionalErrorCode(lastProbeErrorCode);
        }

        @Override
        public String toString() {
            return "ReadinessSnapshot[rev=" + revision
                    + ", passcodeKnown=" + passcodeKnown
                    + ", proxyAck=" + proxyAnnouncementAcknowledged
                    + ", lastProbeAtMs=" + lastProbeAtMs + "]";
        }
    }

    static String encodeWalletJson(WalletSnapshot snap) {
        return WatchWalletSyncJsonCodec.encodeWalletJson(snap);
    }

    static byte[] encodeWalletUtf8(WalletSnapshot snap) {
        return WatchWalletSyncJsonCodec.encodeWalletUtf8(snap);
    }

    static WalletSnapshot decodeWalletJson(String json) {
        return WatchWalletSyncJsonCodec.decodeWalletJson(json);
    }

    static WalletSnapshot decodeWalletUtf8(byte[] utf8) {
        return WatchWalletSyncJsonCodec.decodeWalletUtf8(utf8);
    }

    static ReadinessSnapshot mergeReadinessSnapshots(
            ReadinessSnapshot live,
            WatchReadinessProbe.ProbeResult probe,
            long mergedRevision,
            long fallbackUpdatedAtMs) {
        return WatchWalletSyncJsonCodec.mergeReadinessSnapshots(
                live, probe, mergedRevision, fallbackUpdatedAtMs);
    }

    static String encodeReadinessJson(ReadinessSnapshot snap) {
        return WatchWalletSyncJsonCodec.encodeReadinessJson(snap);
    }

    static byte[] encodeReadinessUtf8(ReadinessSnapshot snap) {
        return WatchWalletSyncJsonCodec.encodeReadinessUtf8(snap);
    }

    static ReadinessSnapshot decodeLiveReadinessJson(String json) {
        return WatchWalletSyncJsonCodec.decodeLiveReadinessJson(json);
    }

    static ReadinessSnapshot decodeReadinessJson(String json) {
        return WatchWalletSyncJsonCodec.decodeReadinessJson(json);
    }

    static ReadinessSnapshot decodeReadinessUtf8(byte[] utf8) {
        return WatchWalletSyncJsonCodec.decodeReadinessUtf8(utf8);
    }

    static String sanitizeOptionalErrorCode(String raw) {
        if (raw == null) {
            return null;
        }
        String clean = AppSyncConduitCodec.sanitizeOptional(raw, MAX_ERROR_CODE_CHARS);
        if (clean == null) {
            return null;
        }
        if (!BridgeCodecSupport.isUppercaseIdentifier(clean, MAX_ERROR_CODE_CHARS)) {
            throw new IllegalArgumentException("Invalid canonical errorCode");
        }
        return clean;
    }
}
