package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Phase A5 §1.4A Wallet and §1.4B Readiness JSON IPC codecs and readiness merge helper backing
 * {@link WatchWalletSyncCodec}. Strictly Android API 33 compatible.
 */
final class WatchWalletSyncJsonCodec {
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

    private WatchWalletSyncJsonCodec() {
    }

    // -------------------------------------------------------------------------
    // §1.4A Wallet JSON Codec
    // -------------------------------------------------------------------------

    static String encodeWalletJson(WatchWalletSyncCodec.WalletSnapshot snap) {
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
        BridgeCodecSupport.appendNullableJsonString(out, snap.lastErrorCode());
        out.append(",\"activeTransferUniqueId\":");
        BridgeCodecSupport.appendNullableJsonString(out, snap.activeTransferUniqueId());
        out.append(",\"activeTransferProgressPct\":").append(snap.activeTransferProgressPct());
        out.append(",\"passes\":[");
        List<WatchWalletSyncCodec.PassItem> list = snap.passes();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append(',');
            WatchWalletSyncCodec.PassItem p = list.get(i);
            out.append("{\"uniqueId\":");
            BridgeCodecSupport.appendJsonString(out, p.uniqueId());
            out.append(",\"passTypeIdentifier\":");
            BridgeCodecSupport.appendJsonString(out, p.passTypeIdentifier());
            out.append(",\"organizationName\":");
            BridgeCodecSupport.appendJsonString(out, p.organizationName());
            out.append(",\"description\":");
            BridgeCodecSupport.appendJsonString(out, p.description());
            out.append(",\"logoText\":");
            BridgeCodecSupport.appendNullableJsonString(out, p.logoText());
            out.append(",\"passStyle\":");
            BridgeCodecSupport.appendJsonString(out, p.passStyle());
            out.append(",\"expirationDate\":");
            BridgeCodecSupport.appendNullableJsonString(out, p.expirationDate());
            out.append(",\"hasBarcode\":").append(p.hasBarcode());
            out.append(",\"hasNfc\":").append(p.hasNfc());
            out.append(",\"fileSizeBytes\":").append(p.fileSizeBytes());
            out.append(",\"source\":");
            BridgeCodecSupport.appendJsonString(out, p.source());
            out.append('}');
        }
        out.append("]}");
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES) {
            throw new IllegalArgumentException("WalletSnapshot JSON exceeds 128 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeWalletUtf8(WatchWalletSyncCodec.WalletSnapshot snap) {
        return BridgeCodecSupport.encodeBoundedJsonUtf8(
                encodeWalletJson(snap), WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES, "WalletSnapshot JSON");
    }

    static WatchWalletSyncCodec.WalletSnapshot decodeWalletJson(String json) {
        return BridgeCodecSupport.decodeJsonString(
                json, WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES, WatchWalletSyncJsonCodec::decodeWalletUtf8);
    }

    static WatchWalletSyncCodec.WalletSnapshot decodeWalletUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid WalletSnapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(
                utf8, WatchWalletSyncCodec.MAX_WALLET_JSON_BYTES, WatchWalletSyncCodec.MAX_JSON_NODES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(decoded, "WalletSnapshot");
        BridgeCodecSupport.requireAllowedKeys(root, WALLET_ROOT_KEYS, "WalletSnapshot");
        int schemaVersion = BridgeCodecSupport.requireInt(root, "schemaVersion");
        UUID pair = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.requireLowercaseCanonicalUuid(root, "epoch");
        long revision = BridgeCodecSupport.requireLong(root, "revision");
        long updatedAtMs = BridgeCodecSupport.requireLong(root, "updatedAtMs");
        WatchWalletSyncCodec.SyncPhase syncPhase = WatchWalletSyncCodec.SyncPhase.valueOf(
                BridgeCodecSupport.requireStrictString(root, "syncPhase"));
        boolean reconciled = BridgeCodecSupport.requireBoolean(root, "reconciled");
        int syncStateVersion = BridgeCodecSupport.requireInt(root, "syncStateVersion");
        int passCount = BridgeCodecSupport.requireInt(root, "passCount");
        String lastErrorCode = BridgeCodecSupport.optionalString(root, "lastErrorCode");
        String activeTransferUniqueId = BridgeCodecSupport.optionalString(root, "activeTransferUniqueId");
        int activeTransferProgressPct = BridgeCodecSupport.requireInt(root, "activeTransferProgressPct");

        Object rawPasses = root.get("passes");
        if (!(rawPasses instanceof List<?> rawList) || rawList.size() > WatchWalletSyncCodec.MAX_PASSES) {
            throw new IllegalArgumentException("Invalid WalletSnapshot passes array");
        }
        List<WatchWalletSyncCodec.PassItem> passes = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            Map<?, ?> entry = BridgeCodecSupport.requireObject(item, "WalletPassItem");
            BridgeCodecSupport.requireAllowedKeys(entry, WALLET_PASS_KEYS, "WalletPassItem");
            passes.add(new WatchWalletSyncCodec.PassItem(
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
        return new WatchWalletSyncCodec.WalletSnapshot(
                schemaVersion, pair, epoch, revision, updatedAtMs, syncPhase,
                reconciled, syncStateVersion, passCount, lastErrorCode,
                activeTransferUniqueId, activeTransferProgressPct, passes);
    }

    // -------------------------------------------------------------------------
    // §1.4B Readiness Merge & JSON Codec
    // -------------------------------------------------------------------------

    static WatchWalletSyncCodec.ReadinessSnapshot mergeReadinessSnapshots(
            WatchWalletSyncCodec.ReadinessSnapshot live,
            WatchReadinessProbe.ProbeResult probe,
            long mergedRevision,
            long fallbackUpdatedAtMs) {
        long liveUpdated = live != null ? live.updatedAtMs() : 0L;
        long probeUpdated = probe != null ? probe.probedAtMs() : 0L;
        long updatedAt = Math.max(liveUpdated, probeUpdated);
        if (updatedAt == 0L) {
            updatedAt = BridgeCodecSupport.clampEpochMs(fallbackUpdatedAtMs);
        }
        return new WatchWalletSyncCodec.ReadinessSnapshot(
                WatchWalletSyncCodec.SCHEMA_VERSION,
                live != null ? live.pair() : null,
                live != null ? live.epoch() : null,
                Math.max(0L, mergedRevision),
                BridgeCodecSupport.clampEpochMs(updatedAt),
                live != null && live.passcodeKnown(),
                live != null ? live.hasPasscodeSet() : null,
                live != null ? live.isPasscodeLocked() : null,
                live != null ? live.unlockWithPhoneEnabled() : null,
                live != null ? live.passcodeSource() : WatchWalletSyncCodec.PASSCODE_SOURCE_NONE,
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

    static String encodeReadinessJson(WatchWalletSyncCodec.ReadinessSnapshot snap) {
        Objects.requireNonNull(snap, "Missing ReadinessSnapshot");
        StringBuilder out = new StringBuilder(512);
        out.append("{\"schemaVersion\":").append(snap.schemaVersion());
        out.append(",\"pair\":");
        BridgeCodecSupport.appendNullableJsonString(out, snap.pair() != null ? snap.pair().toString() : null);
        out.append(",\"epoch\":");
        BridgeCodecSupport.appendNullableJsonString(out, snap.epoch() != null ? snap.epoch().toString() : null);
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
        BridgeCodecSupport.appendNullableJsonString(out, snap.lastProbeErrorCode());
        out.append('}');
        String encoded = out.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES) {
            throw new IllegalArgumentException("ReadinessSnapshot JSON exceeds 16 KiB limit");
        }
        return encoded;
    }

    static byte[] encodeReadinessUtf8(WatchWalletSyncCodec.ReadinessSnapshot snap) {
        return BridgeCodecSupport.encodeBoundedJsonUtf8(
                encodeReadinessJson(snap),
                WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES,
                "ReadinessSnapshot JSON");
    }

    static WatchWalletSyncCodec.ReadinessSnapshot decodeLiveReadinessJson(String json) {
        WatchWalletSyncCodec.ReadinessSnapshot snap = decodeReadinessJson(json);
        if (snap.pair() == null || snap.epoch() == null) {
            throw new IllegalArgumentException("Live ReadinessSnapshot requires pair and epoch");
        }
        return snap;
    }

    static WatchWalletSyncCodec.ReadinessSnapshot decodeReadinessJson(String json) {
        return BridgeCodecSupport.decodeJsonString(
                json, WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES, WatchWalletSyncJsonCodec::decodeReadinessUtf8);
    }

    static WatchWalletSyncCodec.ReadinessSnapshot decodeReadinessUtf8(byte[] utf8) {
        if (utf8 == null || utf8.length == 0 || utf8.length > WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES) {
            throw new IllegalArgumentException("Invalid ReadinessSnapshot UTF-8 size");
        }
        Object decoded = BoundedJson.decode(
                utf8, WatchWalletSyncCodec.MAX_READINESS_JSON_BYTES, WatchWalletSyncCodec.MAX_JSON_NODES);
        Map<?, ?> root = BridgeCodecSupport.requireObject(decoded, "ReadinessSnapshot");
        BridgeCodecSupport.requireAllowedKeys(root, READINESS_ROOT_KEYS, "ReadinessSnapshot");
        int schemaVersion = BridgeCodecSupport.requireInt(root, "schemaVersion");
        UUID pair = BridgeCodecSupport.optionalLowercaseCanonicalUuid(root, "pair");
        UUID epoch = BridgeCodecSupport.optionalLowercaseCanonicalUuid(root, "epoch");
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
        return new WatchWalletSyncCodec.ReadinessSnapshot(
                schemaVersion, pair, epoch, revision, updatedAtMs,
                passcodeKnown, hasPasscodeSet, isPasscodeLocked, unlockWithPhoneEnabled, passcodeSource,
                internetRelayEnabled, internetRelayLegacyS3, proxyAck,
                activeRelayFlows, totalConnected, totalFailed,
                socksConfigured, socksRules,
                lastProbeAtMs, applePayReachable, apnsReachable, bagReachable, cdnReachable,
                probeViaSocks, lastProbeErrorCode);
    }

    private static void appendNullableBoolean(StringBuilder out, Boolean value) {
        if (value == null) {
            out.append("null");
        } else {
            out.append(value.booleanValue());
        }
    }
}
