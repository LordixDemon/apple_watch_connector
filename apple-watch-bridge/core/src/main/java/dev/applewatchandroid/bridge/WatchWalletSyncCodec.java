package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
 * wire codec, operational command helpers, and Phase A5 §1.4A–B JSON IPC codecs.
 *
 * <p>Strictly Android API 33 compatible. Never logs or serializes pass PII ({@code serialNumber},
 * {@code authenticationToken}, barcode/NFC payloads) into IPC JSON snapshots.</p>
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

    static final String COMMAND_SYNC = "WATCH_WALLET_SYNC";
    static final String COMMAND_ADD_PREFIX = "WATCH_WALLET_ADD:";
    static final String COMMAND_REMOVE_PREFIX = "WATCH_WALLET_REMOVE:";
    static final String COMMAND_READINESS_REFRESH = "WATCH_READINESS_REFRESH";

    static final String PASSCODE_SOURCE_PASSBOOK_PROVISIONING = "passbook_provisioning";
    static final String PASSCODE_SOURCE_CONTINUITY_AUTH = "continuity_auth";
    static final String PASSCODE_SOURCE_NONE = "none";

    static final String SOURCE_COMPANION = "companion";
    static final String SOURCE_WATCH = "watch";

    private static final int MAX_PROTO_BYTES = 2 * 1024 * 1024 + 256 * 1024;
    private static final int MAX_PROTO_FIELDS = 16_384;
    private static final int MAX_PROTO_DEPTH = 16;
    private static final int MAX_PROTO_STRING_BYTES = 4096;
    private static final int MAX_MANIFEST_ENTRIES = 256;
    private static final int MAX_SYNC_STATE_ITEMS = 512;
    private static final int MAX_PASS_DATA_PROTO_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ERROR_DATA_BYTES = 32 * 1024;
    private static final int MAX_ERROR_CODE_CHARS = 64;

    private static final Set<String> VALID_PASS_STYLES = Set.of(
            "boardingPass", "coupon", "eventTicket", "storeCard", "generic");
    private static final Set<String> VALID_PASS_SOURCES = Set.of(SOURCE_COMPANION, SOURCE_WATCH);
    private static final Set<String> VALID_PASSCODE_SOURCES = Set.of(
            PASSCODE_SOURCE_PASSBOOK_PROVISIONING,
            PASSCODE_SOURCE_CONTINUITY_AUTH,
            PASSCODE_SOURCE_NONE);

    private static final Set<String> WALLET_ROOT_KEYS = Set.of(
            "schemaVersion",
            "pair",
            "epoch",
            "revision",
            "updatedAtMs",
            "syncPhase",
            "reconciled",
            "syncStateVersion",
            "passCount",
            "lastErrorCode",
            "activeTransferUniqueId",
            "activeTransferProgressPct",
            "passes");

    private static final Set<String> WALLET_PASS_KEYS = Set.of(
            "uniqueId",
            "passTypeIdentifier",
            "organizationName",
            "description",
            "logoText",
            "passStyle",
            "expirationDate",
            "hasBarcode",
            "hasNfc",
            "fileSizeBytes",
            "source");

    private static final Set<String> READINESS_ROOT_KEYS = Set.of(
            "schemaVersion",
            "pair",
            "epoch",
            "revision",
            "updatedAtMs",
            "passcodeKnown",
            "hasPasscodeSet",
            "isPasscodeLocked",
            "unlockWithPhoneEnabled",
            "passcodeSource",
            "internetRelayEnabled",
            "internetRelayLegacyS3",
            "proxyAnnouncementAcknowledged",
            "activeRelayFlows",
            "totalRelayFlowsConnected",
            "totalRelayFlowsFailed",
            "socksProxyConfigured",
            "socksProxyHostRulesCount",
            "lastProbeAtMs",
            "applePayEndpointReachable",
            "apnsEndpointReachable",
            "appStoreBagReachable",
            "appStoreCdnReachable",
            "probeViaSocksProxy",
            "lastProbeErrorCode");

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
            if (lastKnownReconciledHash != null) {
                Arrays.fill(lastKnownReconciledHash, (byte) 0);
            }
            if (syncStateItem != null) {
                syncStateItem.close();
            }
            if (passData != null) {
                Arrays.fill(passData, (byte) 0);
            }
            if (baseManifestHashForPartialUpdate != null) {
                Arrays.fill(baseManifestHashForPartialUpdate, (byte) 0);
            }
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
            if (unrecognizedReconciledStateHash != null) {
                Arrays.fill(unrecognizedReconciledStateHash, (byte) 0);
            }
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
            if (reconciledStateHash != null) {
                Arrays.fill(reconciledStateHash, (byte) 0);
            }
        }
    }

    record RemoteDevicePasscodeStateResponse(
            boolean hasPasscodeSet,
            boolean isPasscodeLocked,
            boolean hasErrorData) {
    }

    // -------------------------------------------------------------------------
    // Binary-Verified syncStateHash Computation
    // -------------------------------------------------------------------------

    /**
     * Binary-verified {@code -[NPKPassSyncState syncStateHash]} ({@code NanoPassKit}
     * {@code 0x1557bc..0x155940}): returns {@code null} (and callers MUST omit the wire field)
     * when empty; otherwise returns the 32-byte SHA-256 of concatenated 20-byte
     * {@code manifestHash} values sorted by {@code uniqueID} ({@link String#compareTo}).
     */
    static byte[] computeSyncStateHash(Map<String, byte[]> manifestHashesByUniqueId) {
        if (manifestHashesByUniqueId == null || manifestHashesByUniqueId.isEmpty()) {
            return null;
        }
        List<String> sortedIds = new ArrayList<>(manifestHashesByUniqueId.keySet());
        Collections.sort(sortedIds);
        MessageDigest sha256 = DurableFileIo.newSha256();
        for (String id : sortedIds) {
            byte[] hash = manifestHashesByUniqueId.get(id);
            if (hash == null || hash.length != 20) {
                throw new IllegalArgumentException("syncStateHash requires 20-byte manifestHash entries");
            }
            sha256.update(hash);
        }
        return sha256.digest();
    }

    static byte[] uuidToBytes(UUID uuid) {
        Objects.requireNonNull(uuid, "Missing UUID");
        byte[] out = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) (msb & 0xFF);
            msb >>>= 8;
        }
        for (int i = 15; i >= 8; i--) {
            out[i] = (byte) (lsb & 0xFF);
            lsb >>>= 8;
        }
        return out;
    }

    static UUID bytesToUuid(byte[] bytes) {
        if (bytes == null || bytes.length != 16) {
            throw new IllegalArgumentException("UUID bytes must be exactly 16 bytes");
        }
        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (bytes[i] & 0xFFL);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (bytes[i] & 0xFFL);
        }
        return new UUID(msb, lsb);
    }

    // -------------------------------------------------------------------------
    // Protobuf Wire Encoders
    // -------------------------------------------------------------------------

    static byte[] encodePassSyncStateChange(PassSyncStateChange msg) {
        Objects.requireNonNull(msg, "Missing PassSyncStateChange");
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        byte[] uuidBytes = uuidToBytes(msg.changeUuid);
        byte[] hash = msg.lastKnownReconciledHash();
        byte[] itemBytes = msg.syncStateItem != null ? encodePassSyncStateItem(msg.syncStateItem) : null;
        byte[] passData = msg.passData();
        byte[] baseHash = msg.baseManifestHashForPartialUpdate();
        try {
            writeBytesField(out, 1, uuidBytes);
            if (hash != null && hash.length > 0) {
                writeBytesField(out, 2, hash);
            }
            // Field 3 (changeType) is required and ALWAYS written (even for 0 = Add).
            writeVarintField(out, 3, msg.changeType);
            writeStringField(out, 4, msg.uniqueId);
            if (itemBytes != null) {
                writeBytesField(out, 5, itemBytes);
            }
            if (passData != null) {
                writeBytesField(out, 6, passData);
            }
            if (msg.passSegmentIndex != null) {
                writeVarintField(out, 7, msg.passSegmentIndex.intValue());
            }
            if (msg.passSegmentTotal != null) {
                writeVarintField(out, 8, msg.passSegmentTotal.intValue());
            }
            if (baseHash != null && baseHash.length > 0) {
                writeBytesField(out, 10, baseHash);
            }
            if (msg.lastKnownReconciledHashVersion != null) {
                writeVarintField(out, 13, msg.lastKnownReconciledHashVersion.intValue());
            }
            return out.toByteArray();
        } finally {
            Arrays.fill(uuidBytes, (byte) 0);
            if (hash != null) Arrays.fill(hash, (byte) 0);
            if (itemBytes != null) Arrays.fill(itemBytes, (byte) 0);
            if (passData != null) Arrays.fill(passData, (byte) 0);
            if (baseHash != null) Arrays.fill(baseHash, (byte) 0);
        }
    }

    static byte[] encodePassSyncStateChangeProcessed(PassSyncStateChangeProcessed msg) {
        Objects.requireNonNull(msg, "Missing PassSyncStateChangeProcessed");
        ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        byte[] uuidBytes = uuidToBytes(msg.acceptedChangeUuid());
        try {
            writeBytesField(out, 1, uuidBytes);
            writeVarintField(out, 2, msg.changeAccepted() ? 1L : 0L);
            if (msg.fullPassRequired()) {
                writeVarintField(out, 3, 1L);
            }
            return out.toByteArray();
        } finally {
            Arrays.fill(uuidBytes, (byte) 0);
        }
    }

    static byte[] encodePassSyncReconciledStateUnrecognized(PassSyncReconciledStateUnrecognized msg) {
        Objects.requireNonNull(msg, "Missing PassSyncReconciledStateUnrecognized");
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] hash = msg.unrecognizedReconciledStateHash();
        byte[] stateBytes = msg.libraryPassSyncState != null
                ? encodePassSyncState(msg.libraryPassSyncState) : null;
        try {
            if (hash != null && hash.length > 0) {
                writeBytesField(out, 1, hash);
            }
            if (stateBytes != null) {
                writeBytesField(out, 2, stateBytes);
            }
            if (msg.unrecognizedReconciledStateVersion != null) {
                writeVarintField(out, 3, msg.unrecognizedReconciledStateVersion.intValue());
            }
            return out.toByteArray();
        } finally {
            if (hash != null) Arrays.fill(hash, (byte) 0);
            if (stateBytes != null) Arrays.fill(stateBytes, (byte) 0);
        }
    }

    static byte[] encodePassSyncProposedReconciledState(PassSyncProposedReconciledState msg) {
        Objects.requireNonNull(msg, "Missing PassSyncProposedReconciledState");
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] stateBytes = msg.proposedReconciledState != null
                ? encodePassSyncState(msg.proposedReconciledState) : null;
        try {
            if (stateBytes != null) {
                writeBytesField(out, 1, stateBytes);
            }
            return out.toByteArray();
        } finally {
            if (stateBytes != null) Arrays.fill(stateBytes, (byte) 0);
        }
    }

    static byte[] encodePassSyncReconciledStateAccepted(PassSyncReconciledStateAccepted msg) {
        Objects.requireNonNull(msg, "Missing PassSyncReconciledStateAccepted");
        byte[] hash = msg.reconciledStateHash();
        if (hash == null || hash.length == 0) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(36);
            writeBytesField(out, 1, hash);
            return out.toByteArray();
        } finally {
            Arrays.fill(hash, (byte) 0);
        }
    }

    static byte[] encodeRemotePasscodeStateResponse(RemoteDevicePasscodeStateResponse msg) {
        Objects.requireNonNull(msg, "Missing RemoteDevicePasscodeStateResponse");
        ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        writeVarintField(out, 1, msg.hasPasscodeSet() ? 1L : 0L);
        writeVarintField(out, 2, msg.isPasscodeLocked() ? 1L : 0L);
        if (msg.hasErrorData()) {
            writeBytesField(out, 3, new byte[] {1});
        }
        return out.toByteArray();
    }

    static byte[] encodePassSyncState(PassSyncState state) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        for (PassSyncStateItem item : state.items()) {
            byte[] encodedItem = encodePassSyncStateItem(item);
            try {
                writeBytesField(out, 1, encodedItem);
            } finally {
                Arrays.fill(encodedItem, (byte) 0);
            }
        }
        if (state.version() != null) {
            writeVarintField(out, 2, state.version().intValue());
        }
        return out.toByteArray();
    }

    static byte[] encodePassSyncStateItem(PassSyncStateItem item) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] serial = item.serialNumberUtf8();
        byte[] manifestHash = item.manifestHash();
        try {
            writeStringField(out, 1, item.passTypeIdentifier());
            writeBytesField(out, 2, serial);
            if (item.sequenceCounter() != null) {
                writeVarintField(out, 3, item.sequenceCounter().intValue());
            }
            writeBytesField(out, 4, manifestHash);
            for (ManifestEntry entry : item.manifestEntries()) {
                byte[] entryBytes = encodeManifestEntry(entry);
                try {
                    writeBytesField(out, 5, entryBytes);
                } finally {
                    Arrays.fill(entryBytes, (byte) 0);
                }
            }
            return out.toByteArray();
        } finally {
            Arrays.fill(serial, (byte) 0);
            Arrays.fill(manifestHash, (byte) 0);
        }
    }

    private static byte[] encodeManifestEntry(ManifestEntry entry) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        writeStringField(out, 1, entry.relativePath());
        writeStringField(out, 2, entry.fileHash());
        return out.toByteArray();
    }

    // -------------------------------------------------------------------------
    // Protobuf Wire Decoders
    // -------------------------------------------------------------------------

    static PassSyncStateChange decodePassSyncStateChange(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncStateChange payload size");
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        UUID changeUuid = null;
        byte[] lastKnownHash = null;
        Integer changeType = null;
        String uniqueId = null;
        PassSyncStateItem item = null;
        byte[] passData = null;
        Integer segIdx = null;
        Integer segTotal = null;
        byte[] baseHash = null;
        Integer hashVersion = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        requireWireType(wire, 2);
                        byte[] rawUuid = reader.bytes(16);
                        try {
                            changeUuid = bytesToUuid(rawUuid);
                        } finally {
                            Arrays.fill(rawUuid, (byte) 0);
                        }
                    }
                    case 2 -> {
                        requireWireType(wire, 2);
                        if (lastKnownHash != null) Arrays.fill(lastKnownHash, (byte) 0);
                        byte[] h = reader.bytes(32);
                        if (h.length == 0) {
                            lastKnownHash = null;
                        } else if (h.length == 32) {
                            lastKnownHash = h;
                        } else {
                            Arrays.fill(h, (byte) 0);
                            throw new IllegalArgumentException("Invalid lastKnownReconciledPassSyncStateHash length");
                        }
                    }
                    case 3 -> {
                        requireWireType(wire, 0);
                        long rawType = reader.varint();
                        if (rawType < 0L || rawType > 2L) {
                            throw new IllegalArgumentException("Invalid PassSyncStateChange changeType");
                        }
                        changeType = (int) rawType;
                    }
                    case 4 -> {
                        requireWireType(wire, 2);
                        uniqueId = reader.utf8String(128);
                    }
                    case 5 -> {
                        requireWireType(wire, 2);
                        if (item != null) item.close();
                        item = decodePassSyncStateItem(reader.message());
                    }
                    case 6 -> {
                        requireWireType(wire, 2);
                        if (passData != null) Arrays.fill(passData, (byte) 0);
                        passData = reader.bytes(MAX_PASS_DATA_PROTO_BYTES);
                    }
                    case 7 -> {
                        requireWireType(wire, 0);
                        segIdx = reader.uint32Bounded(1024);
                    }
                    case 8 -> {
                        requireWireType(wire, 0);
                        segTotal = reader.uint32Bounded(1024);
                    }
                    case 10 -> {
                        requireWireType(wire, 2);
                        if (baseHash != null) Arrays.fill(baseHash, (byte) 0);
                        baseHash = reader.bytes(64);
                    }
                    case 13 -> {
                        requireWireType(wire, 0);
                        hashVersion = reader.uint32Bounded(MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            if (changeUuid == null || changeType == null || uniqueId == null) {
                throw new IllegalArgumentException("PassSyncStateChange missing required field");
            }
            PassSyncStateChange result = new PassSyncStateChange(
                    changeUuid, lastKnownHash, hashVersion, changeType, uniqueId,
                    item, passData, segIdx, segTotal, baseHash);
            ok = true;
            return result;
        } finally {
            if (lastKnownHash != null) Arrays.fill(lastKnownHash, (byte) 0);
            if (item != null) item.close();
            if (passData != null) Arrays.fill(passData, (byte) 0);
            if (baseHash != null) Arrays.fill(baseHash, (byte) 0);
            if (!ok) {
                // Ensure no partial resources leak.
            }
        }
    }

    static PassSyncStateChangeProcessed decodePassSyncStateChangeProcessed(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > 4096) {
            throw new IllegalArgumentException("Invalid PassSyncStateChangeProcessed payload size");
        }
        ProtoReader reader = new ProtoReader(payload, 4096, 64, 4);
        UUID acceptedUuid = null;
        // Binary-verified 0x101b8..0x101d0: changeAccepted defaults to true if absent.
        boolean changeAccepted = true;
        boolean fullPassRequired = false;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wire, 2);
                    byte[] rawUuid = reader.bytes(16);
                    try {
                        acceptedUuid = bytesToUuid(rawUuid);
                    } finally {
                        Arrays.fill(rawUuid, (byte) 0);
                    }
                }
                case 2 -> {
                    requireWireType(wire, 0);
                    changeAccepted = reader.bool();
                }
                case 3 -> {
                    requireWireType(wire, 0);
                    fullPassRequired = reader.bool();
                }
                default -> reader.skip(tag);
            }
        }
        if (acceptedUuid == null) {
            throw new IllegalArgumentException("PassSyncStateChangeProcessed missing acceptedChangeUUID");
        }
        return new PassSyncStateChangeProcessed(acceptedUuid, changeAccepted, fullPassRequired);
    }

    static PassSyncReconciledStateUnrecognized decodePassSyncReconciledStateUnrecognized(byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncReconciledStateUnrecognized payload size");
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        byte[] hash = null;
        PassSyncState libraryState = null;
        Integer version = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        requireWireType(wire, 2);
                        if (hash != null) Arrays.fill(hash, (byte) 0);
                        byte[] h = reader.bytes(32);
                        hash = h.length == 0 ? null : h;
                    }
                    case 2 -> {
                        requireWireType(wire, 2);
                        if (libraryState != null) libraryState.close();
                        libraryState = decodePassSyncState(reader.message());
                    }
                    case 3 -> {
                        requireWireType(wire, 0);
                        version = reader.uint32Bounded(MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            PassSyncReconciledStateUnrecognized result =
                    new PassSyncReconciledStateUnrecognized(hash, libraryState, version);
            libraryState = null;
            ok = true;
            return result;
        } finally {
            if (hash != null) Arrays.fill(hash, (byte) 0);
            if (!ok && libraryState != null) libraryState.close();
        }
    }

    static PassSyncProposedReconciledState decodePassSyncProposedReconciledState(byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncProposedReconciledState payload size");
        }
        ProtoReader reader = new ProtoReader(payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        PassSyncState proposed = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1) {
                    requireWireType(wire, 2);
                    if (proposed != null) proposed.close();
                    proposed = decodePassSyncState(reader.message());
                } else {
                    reader.skip(tag);
                }
            }
            PassSyncProposedReconciledState result = new PassSyncProposedReconciledState(proposed);
            proposed = null;
            ok = true;
            return result;
        } finally {
            if (!ok && proposed != null) proposed.close();
        }
    }

    static PassSyncReconciledStateAccepted decodePassSyncReconciledStateAccepted(byte[] payload) {
        if (payload == null || payload.length > 4096) {
            throw new IllegalArgumentException("Invalid PassSyncReconciledStateAccepted payload size");
        }
        if (payload.length == 0) {
            return new PassSyncReconciledStateAccepted(null);
        }
        ProtoReader reader = new ProtoReader(payload, 4096, 32, 4);
        byte[] hash = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1) {
                    requireWireType(wire, 2);
                    if (hash != null) Arrays.fill(hash, (byte) 0);
                    hash = reader.bytes(32);
                } else {
                    reader.skip(tag);
                }
            }
            return new PassSyncReconciledStateAccepted(hash);
        } finally {
            if (hash != null) Arrays.fill(hash, (byte) 0);
        }
    }

    static RemoteDevicePasscodeStateResponse decodeRemotePasscodeStateResponse(byte[] payload) {
        if (payload == null || payload.length > 64 * 1024) {
            throw new IllegalArgumentException("Invalid RemoteDevicePasscodeStateResponse size");
        }
        ProtoReader reader = new ProtoReader(payload, 64 * 1024, 64, 4);
        boolean hasPasscodeSet = false;
        boolean isPasscodeLocked = false;
        boolean hasErrorData = false;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wire, 0);
                    hasPasscodeSet = reader.bool();
                }
                case 2 -> {
                    requireWireType(wire, 0);
                    isPasscodeLocked = reader.bool();
                }
                case 3 -> {
                    requireWireType(wire, 2);
                    byte[] errBytes = reader.bytes(MAX_ERROR_DATA_BYTES);
                    try {
                        hasErrorData = errBytes.length > 0;
                    } finally {
                        Arrays.fill(errBytes, (byte) 0);
                    }
                }
                default -> reader.skip(tag);
            }
        }
        return new RemoteDevicePasscodeStateResponse(hasPasscodeSet, isPasscodeLocked, hasErrorData);
    }

    private static PassSyncState decodePassSyncState(ProtoReader reader) {
        List<PassSyncStateItem> items = new ArrayList<>();
        Integer version = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        requireWireType(wire, 2);
                        if (items.size() >= MAX_SYNC_STATE_ITEMS) {
                            throw new IllegalArgumentException("Too many PassSyncState items");
                        }
                        items.add(decodePassSyncStateItem(reader.message()));
                    }
                    case 2 -> {
                        requireWireType(wire, 0);
                        version = reader.uint32Bounded(MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            PassSyncState result = new PassSyncState(items, version);
            ok = true;
            return result;
        } finally {
            for (PassSyncStateItem item : items) {
                item.close();
            }
            if (!ok) {
                // Cleaned up above.
            }
        }
    }

    private static PassSyncStateItem decodePassSyncStateItem(ProtoReader reader) {
        String passTypeIdentifier = null;
        byte[] serialUtf8 = null;
        Integer sequenceCounter = null;
        byte[] manifestHash = null;
        List<ManifestEntry> entries = new ArrayList<>();
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        requireWireType(wire, 2);
                        passTypeIdentifier = reader.utf8String(256);
                    }
                    case 2 -> {
                        requireWireType(wire, 2);
                        if (serialUtf8 != null) Arrays.fill(serialUtf8, (byte) 0);
                        serialUtf8 = reader.utf8Bytes(512);
                    }
                    case 3 -> {
                        requireWireType(wire, 0);
                        sequenceCounter = reader.uint32Bounded(Integer.MAX_VALUE);
                    }
                    case 4 -> {
                        requireWireType(wire, 2);
                        if (manifestHash != null) Arrays.fill(manifestHash, (byte) 0);
                        manifestHash = reader.bytes(20);
                    }
                    case 5 -> {
                        requireWireType(wire, 2);
                        if (entries.size() < MAX_MANIFEST_ENTRIES) {
                            entries.add(decodeManifestEntry(reader.message()));
                        } else {
                            reader.skip(tag);
                        }
                    }
                    default -> reader.skip(tag);
                }
            }
            if (passTypeIdentifier == null || serialUtf8 == null || manifestHash == null) {
                throw new IllegalArgumentException("PassSyncStateItem missing required field");
            }
            return new PassSyncStateItem(passTypeIdentifier, serialUtf8, sequenceCounter, manifestHash, entries);
        } finally {
            if (serialUtf8 != null) Arrays.fill(serialUtf8, (byte) 0);
            if (manifestHash != null) Arrays.fill(manifestHash, (byte) 0);
        }
    }

    private static ManifestEntry decodeManifestEntry(ProtoReader reader) {
        String relativePath = null;
        String fileHash = null;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    requireWireType(wire, 2);
                    relativePath = reader.utf8String(1024);
                }
                case 2 -> {
                    requireWireType(wire, 2);
                    fileHash = reader.utf8String(128);
                }
                default -> reader.skip(tag);
            }
        }
        if (relativePath == null || fileHash == null) {
            throw new IllegalArgumentException("ManifestEntry missing required field");
        }
        return new ManifestEntry(relativePath, fileHash);
    }

    // -------------------------------------------------------------------------
    // Frozen §1.4A Wallet IPC JSON Model & Codec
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
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || updatedAtMs < 0L || updatedAtMs > BridgeCodecSupport.MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid WalletSnapshot revision or updatedAtMs");
            }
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

    static String encodeWalletJson(WalletSnapshot snap) {
        Objects.requireNonNull(snap, "Missing WalletSnapshot");
        StringBuilder out = new StringBuilder(512);
        out.append("{\"schemaVersion\":").append(snap.schemaVersion());
        out.append(",\"pair\":");
        BridgeCodecSupport.appendJsonString(out, snap.pair().toString());
        out.append(",\"epoch\":");
        BridgeCodecSupport.appendJsonString(out, snap.epoch().toString());
        out.append(",\"revision\":").append(snap.revision());
        out.append(",\"updatedAtMs\":").append(snap.updatedAtMs());
        out.append(",\"syncPhase\":");
        BridgeCodecSupport.appendJsonString(out, snap.syncPhase().name());
        out.append(",\"reconciled\":").append(snap.reconciled());
        out.append(",\"syncStateVersion\":").append(snap.syncStateVersion());
        out.append(",\"passCount\":").append(snap.passCount());
        out.append(",\"lastErrorCode\":");
        appendNullableJsonString(out, snap.lastErrorCode());
        out.append(",\"activeTransferUniqueId\":");
        appendNullableJsonString(out, snap.activeTransferUniqueId());
        out.append(",\"activeTransferProgressPct\":").append(snap.activeTransferProgressPct());
        out.append(",\"passes\":[");
        List<PassItem> list = snap.passes();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append(',');
            PassItem p = list.get(i);
            out.append("{\"uniqueId\":");
            BridgeCodecSupport.appendJsonString(out, p.uniqueId());
            out.append(",\"passTypeIdentifier\":");
            BridgeCodecSupport.appendJsonString(out, p.passTypeIdentifier());
            out.append(",\"organizationName\":");
            BridgeCodecSupport.appendJsonString(out, p.organizationName());
            out.append(",\"description\":");
            BridgeCodecSupport.appendJsonString(out, p.description());
            out.append(",\"logoText\":");
            appendNullableJsonString(out, p.logoText());
            out.append(",\"passStyle\":");
            BridgeCodecSupport.appendJsonString(out, p.passStyle());
            out.append(",\"expirationDate\":");
            appendNullableJsonString(out, p.expirationDate());
            out.append(",\"hasBarcode\":").append(p.hasBarcode());
            out.append(",\"hasNfc\":").append(p.hasNfc());
            out.append(",\"fileSizeBytes\":").append(p.fileSizeBytes());
            out.append(",\"source\":");
            BridgeCodecSupport.appendJsonString(out, p.source());
            out.append('}');
        }
        out.append("]}");
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_WALLET_JSON_BYTES) {
            throw new IllegalArgumentException("WalletSnapshot JSON exceeds 128 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeWalletUtf8(WalletSnapshot snap) {
        return encodeWalletJson(snap).getBytes(StandardCharsets.UTF_8);
    }

    static WalletSnapshot decodeWalletJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty WalletSnapshot JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeWalletUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static WalletSnapshot decodeWalletUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_WALLET_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid WalletSnapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(utf8, MAX_WALLET_JSON_BYTES, MAX_JSON_NODES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(decoded, "WalletSnapshot");
        BridgeCodecSupport.requireAllowedKeys(root, WALLET_ROOT_KEYS, "WalletSnapshot");
        int schemaVersion = BridgeCodecSupport.requireInt(root, "schemaVersion");
        UUID pair = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long updatedAtMs = BridgeCodecSupport.requireLong(root, "updatedAtMs");
        SyncPhase syncPhase = SyncPhase.valueOf(BridgeCodecSupport.requireStrictString(root, "syncPhase"));
        boolean reconciled = BridgeCodecSupport.requireBoolean(root, "reconciled");
        int syncStateVersion = BridgeCodecSupport.requireInt(root, "syncStateVersion");
        int passCount = BridgeCodecSupport.requireInt(root, "passCount");
        String lastErrorCode = BridgeCodecSupport.optionalString(root, "lastErrorCode");
        String activeTransferUniqueId = BridgeCodecSupport.optionalString(root, "activeTransferUniqueId");
        int activeTransferProgressPct = BridgeCodecSupport.requireInt(root, "activeTransferProgressPct");

        Object rawPasses = root.get("passes");
        if (!(rawPasses instanceof List<?> rawList) || rawList.size() > MAX_PASSES) {
            throw new IllegalArgumentException("Invalid WalletSnapshot passes array");
        }
        List<PassItem> passes = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            Map<?, ?> entry = BridgeCodecSupport.requireObject(item, "WalletPassItem");
            BridgeCodecSupport.requireAllowedKeys(entry, WALLET_PASS_KEYS, "WalletPassItem");
            passes.add(new PassItem(
                    BridgeCodecSupport.requireStrictString(entry, "uniqueId"),
                    BridgeCodecSupport.requireStrictString(entry, "passTypeIdentifier"),
                    BridgeCodecSupport.requireStrictString(entry, "organizationName"),
                    BridgeCodecSupport.requireStrictString(entry, "description"),
                    BridgeCodecSupport.optionalString(entry, "logoText"),
                    BridgeCodecSupport.requireStrictString(entry, "passStyle"),
                    BridgeCodecSupport.optionalString(entry, "expirationDate"),
                    BridgeCodecSupport.requireBoolean(entry, "hasBarcode"),
                    BridgeCodecSupport.requireBoolean(entry, "hasNfc"),
                    BridgeCodecSupport.requireLong(entry, "fileSizeBytes"),
                    BridgeCodecSupport.requireStrictString(entry, "source")));
        }
        return new WalletSnapshot(
                schemaVersion, pair, epoch, revision, updatedAtMs, syncPhase,
                reconciled, syncStateVersion, passCount, lastErrorCode,
                activeTransferUniqueId, activeTransferProgressPct, passes);
    }

    // -------------------------------------------------------------------------
    // Frozen §1.4B Readiness IPC JSON Model, Codec & Merge Helper
    // -------------------------------------------------------------------------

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
                throw new IllegalArgumentException("ReadinessSnapshot pair and epoch must be both present or both null");
            }
            if (revision < 0L || revision > BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || updatedAtMs < 0L || updatedAtMs > BridgeCodecSupport.MAX_EPOCH_MS
                    || lastProbeAtMs < 0L || lastProbeAtMs > BridgeCodecSupport.MAX_EPOCH_MS) {
                throw new IllegalArgumentException("Invalid ReadinessSnapshot timestamps or revision");
            }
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
                    || totalRelayFlowsConnected < 0L || totalRelayFlowsConnected > BridgeCodecSupport.MAX_SAFE_JSON_INT
                    || totalRelayFlowsFailed < 0L || totalRelayFlowsFailed > BridgeCodecSupport.MAX_SAFE_JSON_INT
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

    /**
     * Dynamically merges the live Watch half ({@code live}, nullable when Watch is disconnected)
     * with the offline-persistent local probe half ({@code probe}, nullable before first probe).
     */
    static ReadinessSnapshot mergeReadinessSnapshots(
            ReadinessSnapshot live,
            WatchReadinessProbe.ProbeResult probe,
            long mergedRevision,
            long fallbackUpdatedAtMs) {
        long liveUpdated = live != null ? live.updatedAtMs() : 0L;
        long probeUpdated = probe != null ? probe.probedAtMs() : 0L;
        long updatedAt = Math.max(liveUpdated, probeUpdated);
        if (updatedAt == 0L) {
            updatedAt = BridgeCodecSupport.clampEpochMs(fallbackUpdatedAtMs);
        }
        return new ReadinessSnapshot(
                SCHEMA_VERSION,
                live != null ? live.pair() : null,
                live != null ? live.epoch() : null,
                Math.max(0L, mergedRevision),
                BridgeCodecSupport.clampEpochMs(updatedAt),
                live != null && live.passcodeKnown(),
                live != null ? live.hasPasscodeSet() : null,
                live != null ? live.isPasscodeLocked() : null,
                live != null ? live.unlockWithPhoneEnabled() : null,
                live != null ? live.passcodeSource() : PASSCODE_SOURCE_NONE,
                live != null && live.internetRelayEnabled(),
                live != null && live.internetRelayLegacyS3(),
                live != null && live.proxyAnnouncementAcknowledged(),
                live != null ? live.activeRelayFlows() : 0,
                live != null ? live.totalRelayFlowsConnected() : 0L,
                live != null ? live.totalRelayFlowsFailed() : 0L,
                live != null && live.socksProxyConfigured(),
                live != null ? live.socksProxyHostRulesCount() : 0,
                probe != null ? BridgeCodecSupport.clampEpochMs(probe.probedAtMs()) : 0L,
                probe != null ? Boolean.valueOf(probe.applePayEndpointReachable()) : null,
                probe != null ? Boolean.valueOf(probe.apnsEndpointReachable()) : null,
                probe != null ? Boolean.valueOf(probe.appStoreBagReachable()) : null,
                probe != null ? Boolean.valueOf(probe.appStoreCdnReachable()) : null,
                probe != null && probe.probeViaSocksProxy(),
                probe != null ? probe.lastProbeErrorCode() : null);
    }

    static String encodeReadinessJson(ReadinessSnapshot snap) {
        Objects.requireNonNull(snap, "Missing ReadinessSnapshot");
        StringBuilder out = new StringBuilder(512);
        out.append("{\"schemaVersion\":").append(snap.schemaVersion());
        out.append(",\"pair\":");
        appendNullableJsonString(out, snap.pair() != null ? snap.pair().toString() : null);
        out.append(",\"epoch\":");
        appendNullableJsonString(out, snap.epoch() != null ? snap.epoch().toString() : null);
        out.append(",\"revision\":").append(snap.revision());
        out.append(",\"updatedAtMs\":").append(snap.updatedAtMs());
        out.append(",\"passcodeKnown\":").append(snap.passcodeKnown());
        out.append(",\"hasPasscodeSet\":");
        appendNullableBoolean(out, snap.hasPasscodeSet());
        out.append(",\"isPasscodeLocked\":");
        appendNullableBoolean(out, snap.isPasscodeLocked());
        out.append(",\"unlockWithPhoneEnabled\":");
        appendNullableBoolean(out, snap.unlockWithPhoneEnabled());
        out.append(",\"passcodeSource\":");
        BridgeCodecSupport.appendJsonString(out, snap.passcodeSource());
        out.append(",\"internetRelayEnabled\":").append(snap.internetRelayEnabled());
        out.append(",\"internetRelayLegacyS3\":").append(snap.internetRelayLegacyS3());
        out.append(",\"proxyAnnouncementAcknowledged\":").append(snap.proxyAnnouncementAcknowledged());
        out.append(",\"activeRelayFlows\":").append(snap.activeRelayFlows());
        out.append(",\"totalRelayFlowsConnected\":").append(snap.totalRelayFlowsConnected());
        out.append(",\"totalRelayFlowsFailed\":").append(snap.totalRelayFlowsFailed());
        out.append(",\"socksProxyConfigured\":").append(snap.socksProxyConfigured());
        out.append(",\"socksProxyHostRulesCount\":").append(snap.socksProxyHostRulesCount());
        out.append(",\"lastProbeAtMs\":").append(snap.lastProbeAtMs());
        out.append(",\"applePayEndpointReachable\":");
        appendNullableBoolean(out, snap.applePayEndpointReachable());
        out.append(",\"apnsEndpointReachable\":");
        appendNullableBoolean(out, snap.apnsEndpointReachable());
        out.append(",\"appStoreBagReachable\":");
        appendNullableBoolean(out, snap.appStoreBagReachable());
        out.append(",\"appStoreCdnReachable\":");
        appendNullableBoolean(out, snap.appStoreCdnReachable());
        out.append(",\"probeViaSocksProxy\":").append(snap.probeViaSocksProxy());
        out.append(",\"lastProbeErrorCode\":");
        appendNullableJsonString(out, snap.lastProbeErrorCode());
        out.append('}');
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_READINESS_JSON_BYTES) {
            throw new IllegalArgumentException("ReadinessSnapshot JSON exceeds 16 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeReadinessUtf8(ReadinessSnapshot snap) {
        return encodeReadinessJson(snap).getBytes(StandardCharsets.UTF_8);
    }

    static ReadinessSnapshot decodeLiveReadinessJson(String json) {
        ReadinessSnapshot snap = decodeReadinessJson(json);
        if (snap.pair() == null || snap.epoch() == null) {
            throw new IllegalArgumentException("Live ReadinessSnapshot requires pair and epoch");
        }
        return snap;
    }

    static ReadinessSnapshot decodeReadinessJson(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Empty ReadinessSnapshot JSON");
        }
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return decodeReadinessUtf8(raw);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    static ReadinessSnapshot decodeReadinessUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > MAX_READINESS_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid ReadinessSnapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(utf8, MAX_READINESS_JSON_BYTES, MAX_JSON_NODES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(decoded, "ReadinessSnapshot");
        BridgeCodecSupport.requireAllowedKeys(root, READINESS_ROOT_KEYS, "ReadinessSnapshot");
        int schemaVersion = BridgeCodecSupport.requireInt(root, "schemaVersion");
        UUID pair = optionalLowercaseUuid(root, "pair");
        UUID epoch = optionalLowercaseUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long updatedAtMs = BridgeCodecSupport.requireLong(root, "updatedAtMs");
        boolean passcodeKnown = BridgeCodecSupport.requireBoolean(root, "passcodeKnown");
        Boolean hasPasscodeSet = BridgeCodecSupport.optionalBoolean(root, "hasPasscodeSet");
        Boolean isPasscodeLocked = BridgeCodecSupport.optionalBoolean(root, "isPasscodeLocked");
        Boolean unlockWithPhoneEnabled = BridgeCodecSupport.optionalBoolean(root, "unlockWithPhoneEnabled");
        String passcodeSource = BridgeCodecSupport.requireStrictString(root, "passcodeSource");
        boolean internetRelayEnabled = BridgeCodecSupport.requireBoolean(root, "internetRelayEnabled");
        boolean internetRelayLegacyS3 = BridgeCodecSupport.requireBoolean(root, "internetRelayLegacyS3");
        boolean proxyAck = BridgeCodecSupport.requireBoolean(root, "proxyAnnouncementAcknowledged");
        int activeRelayFlows = BridgeCodecSupport.requireInt(root, "activeRelayFlows");
        long totalConnected = BridgeCodecSupport.requireLong(root, "totalRelayFlowsConnected");
        long totalFailed = BridgeCodecSupport.requireLong(root, "totalRelayFlowsFailed");
        boolean socksConfigured = BridgeCodecSupport.requireBoolean(root, "socksProxyConfigured");
        int socksRules = BridgeCodecSupport.requireInt(root, "socksProxyHostRulesCount");
        long lastProbeAtMs = BridgeCodecSupport.requireLong(root, "lastProbeAtMs");
        Boolean applePayReachable = BridgeCodecSupport.optionalBoolean(root, "applePayEndpointReachable");
        Boolean apnsReachable = BridgeCodecSupport.optionalBoolean(root, "apnsEndpointReachable");
        Boolean bagReachable = BridgeCodecSupport.optionalBoolean(root, "appStoreBagReachable");
        Boolean cdnReachable = BridgeCodecSupport.optionalBoolean(root, "appStoreCdnReachable");
        boolean probeViaSocks = BridgeCodecSupport.requireBoolean(root, "probeViaSocksProxy");
        String lastProbeErrorCode = BridgeCodecSupport.optionalString(root, "lastProbeErrorCode");
        return new ReadinessSnapshot(
                schemaVersion, pair, epoch, revision, updatedAtMs,
                passcodeKnown, hasPasscodeSet, isPasscodeLocked, unlockWithPhoneEnabled, passcodeSource,
                internetRelayEnabled, internetRelayLegacyS3, proxyAck,
                activeRelayFlows, totalConnected, totalFailed,
                socksConfigured, socksRules,
                lastProbeAtMs, applePayReachable, apnsReachable, bagReachable, cdnReachable,
                probeViaSocks, lastProbeErrorCode);
    }

    // -------------------------------------------------------------------------
    // Internal Helpers & Bounded Protobuf Primitives
    // -------------------------------------------------------------------------

    private static UUID optionalLowercaseUuid(Map<?, ?> map, String key) {
        String raw = BridgeCodecSupport.optionalString(map, key);
        if (raw == null) {
            return null;
        }
        if (!BridgeCodecSupport.isLowercaseCanonicalUuid(raw)) {
            throw new IllegalArgumentException("Invalid lowercase UUID field: " + key);
        }
        return UUID.fromString(raw);
    }

    static String sanitizeOptionalErrorCode(String raw) {
        if (raw == null) {
            return null;
        }
        String clean = AppSyncConduitCodec.sanitizeOptional(raw, MAX_ERROR_CODE_CHARS);
        if (clean == null) {
            return null;
        }
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_';
            if (!ok) {
                throw new IllegalArgumentException("Invalid canonical errorCode");
            }
        }
        return clean;
    }

    private static void appendNullableJsonString(StringBuilder out, String value) {
        if (value == null) {
            out.append("null");
        } else {
            BridgeCodecSupport.appendJsonString(out, value);
        }
    }

    private static void appendNullableBoolean(StringBuilder out, Boolean value) {
        if (value == null) {
            out.append("null");
        } else {
            out.append(value.booleanValue());
        }
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        while ((current & ~0x7FL) != 0L) {
            out.write(((int) current & 0x7F) | 0x80);
            current >>>= 7;
        }
        out.write((int) current);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeVarint(out, ((long) fieldNumber << 3));
        writeVarint(out, value);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] value) {
        writeVarint(out, ((long) fieldNumber << 3) | 2L);
        writeVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeStringField(ByteArrayOutputStream out, int fieldNumber, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        try {
            writeBytesField(out, fieldNumber, utf8);
        } finally {
            Arrays.fill(utf8, (byte) 0);
        }
    }

    private static void requireWireType(int actual, int expected) {
        if (actual != expected) {
            throw new IllegalArgumentException("Unexpected Wallet protobuf wire type");
        }
    }

    private static final class ProtoReader {
        private final byte[] data;
        private final int end;
        private final int[] fields;
        private final int maxFields;
        private final int depth;
        private final int maxDepth;
        private int offset;

        ProtoReader(byte[] data, int maxBytes, int maxFields, int maxDepth) {
            if (data == null || data.length > maxBytes) {
                throw new IllegalArgumentException("Invalid Wallet protobuf size");
            }
            this.data = data;
            this.offset = 0;
            this.end = data.length;
            this.fields = new int[] {0};
            this.maxFields = maxFields;
            this.depth = 0;
            this.maxDepth = maxDepth;
        }

        private ProtoReader(byte[] data, int offset, int end, int[] fields, int maxFields, int depth, int maxDepth) {
            this.data = data;
            this.offset = offset;
            this.end = end;
            this.fields = fields;
            this.maxFields = maxFields;
            this.depth = depth;
            this.maxDepth = maxDepth;
        }

        boolean hasNext() {
            return offset < end;
        }

        int tag() {
            if (++fields[0] > maxFields) {
                throw new IllegalArgumentException("Too many Wallet protobuf fields");
            }
            long raw = varint();
            if (raw <= 0L || raw > 0xFFFF_FFFFL || (raw >>> 3) == 0L) {
                throw new IllegalArgumentException("Invalid Wallet protobuf tag");
            }
            return (int) raw;
        }

        long varint() {
            long result = 0L;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int value = data[offset++] & 0xFF;
                if (shift == 63 && (value & 254) != 0) {
                    throw new IllegalArgumentException("Wallet protobuf varint overflow");
                }
                result |= (long) (value & 127) << shift;
                if ((value & 128) == 0) {
                    return result;
                }
            }
            throw new IllegalArgumentException("Invalid Wallet protobuf varint");
        }

        boolean bool() {
            long value = varint();
            if (value != 0L && value != 1L) {
                throw new IllegalArgumentException("Invalid Wallet protobuf bool");
            }
            return value == 1L;
        }

        int uint32Bounded(int max) {
            long value = varint();
            if (value < 0L || value > max) {
                throw new IllegalArgumentException("Wallet protobuf uint32 out of bounds");
            }
            return (int) value;
        }

        int length() {
            long len = varint();
            if (len < 0L || len > (long) (end - offset)) {
                throw new IllegalArgumentException("Truncated Wallet length-delimited field");
            }
            return (int) len;
        }

        ProtoReader message() {
            if (depth >= maxDepth) {
                throw new IllegalArgumentException("Wallet protobuf nesting depth exceeded");
            }
            int len = length();
            ProtoReader sub = new ProtoReader(data, offset, offset + len, fields, maxFields, depth + 1, maxDepth);
            offset += len;
            return sub;
        }

        byte[] bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Wallet protobuf bytes field exceeds bound");
            }
            byte[] copy = Arrays.copyOfRange(data, offset, offset + len);
            offset += len;
            return copy;
        }

        byte[] utf8Bytes(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Wallet protobuf UTF-8 field exceeds bound");
            }
            if (!AppleBinaryPropertyList.isValidUtf8(data, offset, len)) {
                throw new IllegalArgumentException("Invalid UTF-8 in Wallet protobuf field");
            }
            byte[] copy = Arrays.copyOfRange(data, offset, offset + len);
            offset += len;
            return copy;
        }

        String utf8String(int maxBytes) {
            int len = length();
            if (len > maxBytes) {
                throw new IllegalArgumentException("Wallet protobuf string exceeds bound");
            }
            try {
                String text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, offset, len))
                        .toString();
                offset += len;
                return text;
            } catch (CharacterCodingException badUtf8) {
                throw new IllegalArgumentException("Invalid UTF-8 in Wallet protobuf string", badUtf8);
            }
        }

        void skip(int tag) {
            switch (tag & 7) {
                case 0 -> varint();
                case 1 -> requireAdvance(8);
                case 2 -> {
                    int len = length();
                    offset += len;
                }
                case 5 -> requireAdvance(4);
                default -> throw new IllegalArgumentException("Unsupported Wallet protobuf wire type");
            }
        }

        private void require(int count) {
            if (offset + count > end) {
                throw new IllegalArgumentException("Truncated Wallet protobuf");
            }
        }

        private void requireAdvance(int count) {
            require(count);
            offset += count;
        }
    }
}
