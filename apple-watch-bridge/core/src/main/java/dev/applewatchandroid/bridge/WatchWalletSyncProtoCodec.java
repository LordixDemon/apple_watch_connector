package dev.applewatchandroid.bridge;

import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Binary-verified {@code NPKProto*} Types {@code 40–44} and {@code passbook.provisioning}
 * Type {@code 109} protobuf encoders, decoders, and {@code syncStateHash} helpers backing
 * {@link WatchWalletSyncCodec}. Strictly Android API 33 compatible.
 */
final class WatchWalletSyncProtoCodec {
    private static final int MAX_PROTO_BYTES = 2 * 1024 * 1024 + 256 * 1024;
    private static final int MAX_PROTO_FIELDS = 16_384;
    private static final int MAX_PROTO_DEPTH = 16;
    private static final int MAX_MANIFEST_ENTRIES = 256;
    private static final int MAX_PASS_DATA_PROTO_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ERROR_DATA_BYTES = 32 * 1024;

    private WatchWalletSyncProtoCodec() {
    }

    // -------------------------------------------------------------------------
    // Binary-Verified syncStateHash & UUID Wire Helpers
    // -------------------------------------------------------------------------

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

    static byte[] encodePassSyncStateChange(WatchWalletSyncCodec.PassSyncStateChange msg) {
        Objects.requireNonNull(msg, "Missing PassSyncStateChange");
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        byte[] uuidBytes = uuidToBytes(msg.changeUuid);
        byte[] hash = msg.lastKnownReconciledHash();
        byte[] itemBytes = msg.syncStateItem != null ? encodePassSyncStateItem(msg.syncStateItem) : null;
        byte[] passData = msg.passData();
        byte[] baseHash = msg.baseManifestHashForPartialUpdate();
        try {
            BoundedProtobufWire.writeBytesField(out, 1, uuidBytes);
            if (hash != null && hash.length > 0) {
                BoundedProtobufWire.writeBytesField(out, 2, hash);
            }
            // Field 3 (changeType) is required and ALWAYS written (even for 0 = Add).
            BoundedProtobufWire.writeVarintField(out, 3, msg.changeType);
            BoundedProtobufWire.writeStringField(out, 4, msg.uniqueId);
            if (itemBytes != null) {
                BoundedProtobufWire.writeBytesField(out, 5, itemBytes);
            }
            if (passData != null) {
                BoundedProtobufWire.writeBytesField(out, 6, passData);
            }
            if (msg.passSegmentIndex != null) {
                BoundedProtobufWire.writeVarintField(out, 7, msg.passSegmentIndex.intValue());
            }
            if (msg.passSegmentTotal != null) {
                BoundedProtobufWire.writeVarintField(out, 8, msg.passSegmentTotal.intValue());
            }
            if (baseHash != null && baseHash.length > 0) {
                BoundedProtobufWire.writeBytesField(out, 10, baseHash);
            }
            if (msg.lastKnownReconciledHashVersion != null) {
                BoundedProtobufWire.writeVarintField(out, 13, msg.lastKnownReconciledHashVersion.intValue());
            }
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(uuidBytes);
            BridgeCodecSupport.wipe(hash);
            BridgeCodecSupport.wipe(itemBytes);
            BridgeCodecSupport.wipe(passData);
            BridgeCodecSupport.wipe(baseHash);
        }
    }

    static byte[] encodePassSyncStateChangeProcessed(WatchWalletSyncCodec.PassSyncStateChangeProcessed msg) {
        Objects.requireNonNull(msg, "Missing PassSyncStateChangeProcessed");
        ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        byte[] uuidBytes = uuidToBytes(msg.acceptedChangeUuid());
        try {
            BoundedProtobufWire.writeBytesField(out, 1, uuidBytes);
            BoundedProtobufWire.writeVarintField(out, 2, msg.changeAccepted() ? 1L : 0L);
            if (msg.fullPassRequired()) {
                BoundedProtobufWire.writeVarintField(out, 3, 1L);
            }
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(uuidBytes);
        }
    }

    static byte[] encodePassSyncReconciledStateUnrecognized(
            WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized msg) {
        Objects.requireNonNull(msg, "Missing PassSyncReconciledStateUnrecognized");
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] hash = msg.unrecognizedReconciledStateHash();
        byte[] stateBytes = msg.libraryPassSyncState != null
                ? encodePassSyncState(msg.libraryPassSyncState) : null;
        try {
            if (hash != null && hash.length > 0) {
                BoundedProtobufWire.writeBytesField(out, 1, hash);
            }
            if (stateBytes != null) {
                BoundedProtobufWire.writeBytesField(out, 2, stateBytes);
            }
            if (msg.unrecognizedReconciledStateVersion != null) {
                BoundedProtobufWire.writeVarintField(out, 3, msg.unrecognizedReconciledStateVersion.intValue());
            }
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(hash);
            BridgeCodecSupport.wipe(stateBytes);
        }
    }

    static byte[] encodePassSyncProposedReconciledState(
            WatchWalletSyncCodec.PassSyncProposedReconciledState msg) {
        Objects.requireNonNull(msg, "Missing PassSyncProposedReconciledState");
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] stateBytes = msg.proposedReconciledState != null
                ? encodePassSyncState(msg.proposedReconciledState) : null;
        try {
            if (stateBytes != null) {
                BoundedProtobufWire.writeBytesField(out, 1, stateBytes);
            }
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(stateBytes);
        }
    }

    static byte[] encodePassSyncReconciledStateAccepted(
            WatchWalletSyncCodec.PassSyncReconciledStateAccepted msg) {
        Objects.requireNonNull(msg, "Missing PassSyncReconciledStateAccepted");
        byte[] hash = msg.reconciledStateHash();
        if (hash == null || hash.length == 0) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(36);
            BoundedProtobufWire.writeBytesField(out, 1, hash);
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(hash);
        }
    }

    static byte[] encodeRemotePasscodeStateResponse(
            WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse msg) {
        Objects.requireNonNull(msg, "Missing RemoteDevicePasscodeStateResponse");
        ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        BoundedProtobufWire.writeVarintField(out, 1, msg.hasPasscodeSet() ? 1L : 0L);
        BoundedProtobufWire.writeVarintField(out, 2, msg.isPasscodeLocked() ? 1L : 0L);
        if (msg.hasErrorData()) {
            BoundedProtobufWire.writeBytesField(out, 3, new byte[] {1});
        }
        return out.toByteArray();
    }

    static byte[] encodePassSyncState(WatchWalletSyncCodec.PassSyncState state) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        for (WatchWalletSyncCodec.PassSyncStateItem item : state.items()) {
            byte[] encodedItem = encodePassSyncStateItem(item);
            try {
                BoundedProtobufWire.writeBytesField(out, 1, encodedItem);
            } finally {
                BridgeCodecSupport.wipe(encodedItem);
            }
        }
        if (state.version() != null) {
            BoundedProtobufWire.writeVarintField(out, 2, state.version().intValue());
        }
        return out.toByteArray();
    }

    static byte[] encodePassSyncStateItem(WatchWalletSyncCodec.PassSyncStateItem item) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        byte[] serial = item.serialNumberUtf8();
        byte[] manifestHash = item.manifestHash();
        try {
            BoundedProtobufWire.writeStringField(out, 1, item.passTypeIdentifier());
            BoundedProtobufWire.writeBytesField(out, 2, serial);
            if (item.sequenceCounter() != null) {
                BoundedProtobufWire.writeVarintField(out, 3, item.sequenceCounter().intValue());
            }
            BoundedProtobufWire.writeBytesField(out, 4, manifestHash);
            for (WatchWalletSyncCodec.ManifestEntry entry : item.manifestEntries()) {
                byte[] entryBytes = encodeManifestEntry(entry);
                try {
                    BoundedProtobufWire.writeBytesField(out, 5, entryBytes);
                } finally {
                    BridgeCodecSupport.wipe(entryBytes);
                }
            }
            return out.toByteArray();
        } finally {
            BridgeCodecSupport.wipe(serial);
            BridgeCodecSupport.wipe(manifestHash);
        }
    }

    private static byte[] encodeManifestEntry(WatchWalletSyncCodec.ManifestEntry entry) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        BoundedProtobufWire.writeStringField(out, 1, entry.relativePath());
        BoundedProtobufWire.writeStringField(out, 2, entry.fileHash());
        return out.toByteArray();
    }

    // -------------------------------------------------------------------------
    // Protobuf Wire Decoders
    // -------------------------------------------------------------------------

    static WatchWalletSyncCodec.PassSyncStateChange decodePassSyncStateChange(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncStateChange payload size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(
                payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        UUID changeUuid = null;
        byte[] lastKnownHash = null;
        Integer changeType = null;
        String uniqueId = null;
        WatchWalletSyncCodec.PassSyncStateItem item = null;
        byte[] passData = null;
        Integer segIdx = null;
        Integer segTotal = null;
        byte[] baseHash = null;
        Integer hashVersion = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        byte[] rawUuid = reader.bytes(16);
                        try {
                            changeUuid = bytesToUuid(rawUuid);
                        } finally {
                            BridgeCodecSupport.wipe(rawUuid);
                        }
                    }
                    case 2 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(lastKnownHash);
                        byte[] h = reader.bytes(32);
                        if (h.length == 0) {
                            lastKnownHash = null;
                        } else if (h.length == 32) {
                            lastKnownHash = h;
                        } else {
                            BridgeCodecSupport.wipe(h);
                            throw new IllegalArgumentException(
                                    "Invalid lastKnownReconciledPassSyncStateHash length");
                        }
                    }
                    case 3 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        long rawType = reader.varint();
                        if (rawType < 0L || rawType > 2L) {
                            throw new IllegalArgumentException("Invalid PassSyncStateChange changeType");
                        }
                        changeType = (int) rawType;
                    }
                    case 4 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        uniqueId = reader.utf8String(128);
                    }
                    case 5 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        if (item != null) item.close();
                        item = decodePassSyncStateItem(reader.message());
                    }
                    case 6 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(passData);
                        passData = reader.bytes(MAX_PASS_DATA_PROTO_BYTES);
                    }
                    case 7 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        segIdx = reader.uint32Bounded(1024);
                    }
                    case 8 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        segTotal = reader.uint32Bounded(1024);
                    }
                    case 10 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(baseHash);
                        baseHash = reader.bytes(64);
                    }
                    case 13 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        hashVersion = reader.uint32Bounded(WatchWalletSyncCodec.MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            if (changeUuid == null || changeType == null || uniqueId == null) {
                throw new IllegalArgumentException("PassSyncStateChange missing required field");
            }
            return new WatchWalletSyncCodec.PassSyncStateChange(
                    changeUuid, lastKnownHash, hashVersion, changeType, uniqueId,
                    item, passData, segIdx, segTotal, baseHash);
        } finally {
            BridgeCodecSupport.wipe(lastKnownHash);
            if (item != null) item.close();
            BridgeCodecSupport.wipe(passData);
            BridgeCodecSupport.wipe(baseHash);
        }
    }

    static WatchWalletSyncCodec.PassSyncStateChangeProcessed decodePassSyncStateChangeProcessed(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > 4096) {
            throw new IllegalArgumentException("Invalid PassSyncStateChangeProcessed payload size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(payload, 4096, 64, 4);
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
                    BoundedProtobufWire.requireWireType(wire, 2);
                    byte[] rawUuid = reader.bytes(16);
                    try {
                        acceptedUuid = bytesToUuid(rawUuid);
                    } finally {
                        BridgeCodecSupport.wipe(rawUuid);
                    }
                }
                case 2 -> {
                    BoundedProtobufWire.requireWireType(wire, 0);
                    changeAccepted = reader.bool();
                }
                case 3 -> {
                    BoundedProtobufWire.requireWireType(wire, 0);
                    fullPassRequired = reader.bool();
                }
                default -> reader.skip(tag);
            }
        }
        if (acceptedUuid == null) {
            throw new IllegalArgumentException("PassSyncStateChangeProcessed missing acceptedChangeUUID");
        }
        return new WatchWalletSyncCodec.PassSyncStateChangeProcessed(
                acceptedUuid, changeAccepted, fullPassRequired);
    }

    static WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized decodePassSyncReconciledStateUnrecognized(
            byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncReconciledStateUnrecognized payload size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(
                payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        byte[] hash = null;
        WatchWalletSyncCodec.PassSyncState libraryState = null;
        Integer version = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(hash);
                        byte[] h = reader.bytes(32);
                        hash = h.length == 0 ? null : h;
                    }
                    case 2 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        if (libraryState != null) libraryState.close();
                        libraryState = decodePassSyncState(reader.message());
                    }
                    case 3 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        version = reader.uint32Bounded(WatchWalletSyncCodec.MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized result =
                    new WatchWalletSyncCodec.PassSyncReconciledStateUnrecognized(hash, libraryState, version);
            libraryState = null;
            ok = true;
            return result;
        } finally {
            BridgeCodecSupport.wipe(hash);
            if (!ok && libraryState != null) libraryState.close();
        }
    }

    static WatchWalletSyncCodec.PassSyncProposedReconciledState decodePassSyncProposedReconciledState(
            byte[] payload) {
        if (payload == null || payload.length > MAX_PROTO_BYTES) {
            throw new IllegalArgumentException("Invalid PassSyncProposedReconciledState payload size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(
                payload, MAX_PROTO_BYTES, MAX_PROTO_FIELDS, MAX_PROTO_DEPTH);
        WatchWalletSyncCodec.PassSyncState proposed = null;
        boolean ok = false;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1) {
                    BoundedProtobufWire.requireWireType(wire, 2);
                    if (proposed != null) proposed.close();
                    proposed = decodePassSyncState(reader.message());
                } else {
                    reader.skip(tag);
                }
            }
            WatchWalletSyncCodec.PassSyncProposedReconciledState result =
                    new WatchWalletSyncCodec.PassSyncProposedReconciledState(proposed);
            proposed = null;
            ok = true;
            return result;
        } finally {
            if (!ok && proposed != null) proposed.close();
        }
    }

    static WatchWalletSyncCodec.PassSyncReconciledStateAccepted decodePassSyncReconciledStateAccepted(
            byte[] payload) {
        if (payload == null || payload.length > 4096) {
            throw new IllegalArgumentException("Invalid PassSyncReconciledStateAccepted payload size");
        }
        if (payload.length == 0) {
            return new WatchWalletSyncCodec.PassSyncReconciledStateAccepted(null);
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(payload, 4096, 32, 4);
        byte[] hash = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                if (field == 1) {
                    BoundedProtobufWire.requireWireType(wire, 2);
                    BridgeCodecSupport.wipe(hash);
                    hash = reader.bytes(32);
                } else {
                    reader.skip(tag);
                }
            }
            return new WatchWalletSyncCodec.PassSyncReconciledStateAccepted(hash);
        } finally {
            BridgeCodecSupport.wipe(hash);
        }
    }

    static WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse decodeRemotePasscodeStateResponse(
            byte[] payload) {
        if (payload == null || payload.length > 64 * 1024) {
            throw new IllegalArgumentException("Invalid RemoteDevicePasscodeStateResponse size");
        }
        BoundedProtobufWire.Reader reader = new BoundedProtobufWire.Reader(payload, 64 * 1024, 64, 4);
        boolean hasPasscodeSet = false;
        boolean isPasscodeLocked = false;
        boolean hasErrorData = false;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    BoundedProtobufWire.requireWireType(wire, 0);
                    hasPasscodeSet = reader.bool();
                }
                case 2 -> {
                    BoundedProtobufWire.requireWireType(wire, 0);
                    isPasscodeLocked = reader.bool();
                }
                case 3 -> {
                    BoundedProtobufWire.requireWireType(wire, 2);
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
        return new WatchWalletSyncCodec.RemoteDevicePasscodeStateResponse(
                hasPasscodeSet, isPasscodeLocked, hasErrorData);
    }

    private static WatchWalletSyncCodec.PassSyncState decodePassSyncState(BoundedProtobufWire.Reader reader) {
        List<WatchWalletSyncCodec.PassSyncStateItem> items = new ArrayList<>();
        Integer version = null;
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        if (items.size() >= WatchWalletSyncCodec.MAX_SYNC_STATE_ITEMS) {
                            throw new IllegalArgumentException("Too many PassSyncState items");
                        }
                        items.add(decodePassSyncStateItem(reader.message()));
                    }
                    case 2 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        version = reader.uint32Bounded(WatchWalletSyncCodec.MAX_SYNC_STATE_VERSION);
                    }
                    default -> reader.skip(tag);
                }
            }
            return new WatchWalletSyncCodec.PassSyncState(items, version);
        } finally {
            for (WatchWalletSyncCodec.PassSyncStateItem item : items) {
                item.close();
            }
        }
    }

    private static WatchWalletSyncCodec.PassSyncStateItem decodePassSyncStateItem(
            BoundedProtobufWire.Reader reader) {
        String passTypeIdentifier = null;
        byte[] serialUtf8 = null;
        Integer sequenceCounter = null;
        byte[] manifestHash = null;
        List<WatchWalletSyncCodec.ManifestEntry> entries = new ArrayList<>();
        try {
            while (reader.hasNext()) {
                int tag = reader.tag();
                int field = tag >>> 3;
                int wire = tag & 7;
                switch (field) {
                    case 1 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        passTypeIdentifier = reader.utf8String(256);
                    }
                    case 2 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(serialUtf8);
                        serialUtf8 = reader.utf8Bytes(512);
                    }
                    case 3 -> {
                        BoundedProtobufWire.requireWireType(wire, 0);
                        sequenceCounter = reader.uint32Bounded(Integer.MAX_VALUE);
                    }
                    case 4 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
                        BridgeCodecSupport.wipe(manifestHash);
                        manifestHash = reader.bytes(20);
                    }
                    case 5 -> {
                        BoundedProtobufWire.requireWireType(wire, 2);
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
            return new WatchWalletSyncCodec.PassSyncStateItem(
                    passTypeIdentifier, serialUtf8, sequenceCounter, manifestHash, entries);
        } finally {
            BridgeCodecSupport.wipe(serialUtf8);
            BridgeCodecSupport.wipe(manifestHash);
        }
    }

    private static WatchWalletSyncCodec.ManifestEntry decodeManifestEntry(BoundedProtobufWire.Reader reader) {
        String relativePath = null;
        String fileHash = null;
        while (reader.hasNext()) {
            int tag = reader.tag();
            int field = tag >>> 3;
            int wire = tag & 7;
            switch (field) {
                case 1 -> {
                    BoundedProtobufWire.requireWireType(wire, 2);
                    relativePath = reader.utf8String(1024);
                }
                case 2 -> {
                    BoundedProtobufWire.requireWireType(wire, 2);
                    fileHash = reader.utf8String(128);
                }
                default -> reader.skip(tag);
            }
        }
        if (relativePath == null || fileHash == null) {
            throw new IllegalArgumentException("ManifestEntry missing required field");
        }
        return new WatchWalletSyncCodec.ManifestEntry(relativePath, fileHash);
    }
}
