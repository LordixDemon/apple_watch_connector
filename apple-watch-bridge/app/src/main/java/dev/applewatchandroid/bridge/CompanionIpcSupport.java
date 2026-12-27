package dev.applewatchandroid.bridge;

import android.os.Bundle;
import android.os.Messenger;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Shared Android Binder IPC response builders, Watch session validators, argument parsers, and
 * live-domain query utilities for {@link CompanionBridgeService} handlers and transfer dispatchers.
 * Strictly Android API 33 compatible.
 */
final class CompanionIpcSupport {
    @FunctionalInterface
    interface ReplySender {
        void send(Messenger replyTo, Bundle payload);
    }

    @FunctionalInterface
    interface LiveDomainQuery<T> {
        T query(BridgeIpcDispatcher dispatcher, UUID pair, UUID epoch);
    }

    private CompanionIpcSupport() {
    }

    static Bundle response(String requestId, String status) {
        return response(Bundle::new, requestId, status);
    }

    static Bundle response(Supplier<Bundle> bundleFactory, String requestId, String status) {
        Bundle out = bundleFactory.get();
        out.putInt("version", 1);
        out.putString("requestId", requestId);
        out.putString("status", status);
        return out;
    }

    static Bundle reply(Supplier<Bundle> bundleFactory, String requestId, String status, boolean accepted) {
        Bundle out = response(bundleFactory, requestId, status);
        out.putBoolean("accepted", accepted);
        return out;
    }

    static Bundle errorReply(
            Supplier<Bundle> bundleFactory, String requestId, String status, String errorCode) {
        return asyncReceipt(bundleFactory, requestId, status, false, errorCode);
    }

    static Bundle asyncReceipt(String requestId, String status, boolean accepted, String errorCode) {
        return asyncReceipt(Bundle::new, requestId, status, accepted, errorCode);
    }

    static Bundle asyncReceipt(
            Supplier<Bundle> bundleFactory,
            String requestId,
            String status,
            boolean accepted,
            String errorCode) {
        Bundle out = reply(bundleFactory, requestId, status, accepted);
        if (errorCode != null && !errorCode.isEmpty()) {
            out.putString("errorCode", errorCode);
        }
        return out;
    }

    static String statusForSessionError(String errorCode) {
        return "WATCH_NOT_CONNECTED".equals(errorCode) ? "UNAVAILABLE" : "REJECTED";
    }

    /**
     * Validates required {@code pairId} and {@code epoch} arguments against the active Watch
     * session using case-insensitive UUID comparison.
     */
    static String validateRequiredWatchSession(
            Bundle data,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (!connected || currentPair == null || currentEpoch == null) {
            return "WATCH_NOT_CONNECTED";
        }
        if (data == null) {
            return "SESSION_MISMATCH";
        }
        String reqPair = data.getString("pairId");
        String reqEpoch = data.getString("epoch");
        if (!BridgeCodecSupport.isCanonicalUuid(reqPair)
                || !reqPair.equalsIgnoreCase(currentPair)
                || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                || !reqEpoch.equalsIgnoreCase(currentEpoch.toString())) {
            return "SESSION_MISMATCH";
        }
        return null;
    }

    /**
     * Validates optional {@code pairId} and {@code epoch} Bundle arguments against the active
     * Watch session using case-sensitive string comparison (fail-closed on non-String values).
     */
    @SuppressWarnings("deprecation")
    static String validateOptionalWatchSession(
            Bundle data,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (!connected || currentPair == null || currentEpoch == null) {
            return "WATCH_NOT_CONNECTED";
        }
        if (data != null) {
            if (data.containsKey("pairId")) {
                Object rawPair = data.get("pairId");
                if (rawPair != null) {
                    if (!(rawPair instanceof String reqPair)
                            || !BridgeCodecSupport.isCanonicalUuid(reqPair)
                            || !reqPair.equals(currentPair)) {
                        return "SESSION_MISMATCH";
                    }
                }
            }
            if (data.containsKey("epoch")) {
                Object rawEpoch = data.get("epoch");
                if (rawEpoch != null) {
                    if (!(rawEpoch instanceof String reqEpoch)
                            || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                            || !reqEpoch.equals(currentEpoch.toString())) {
                        return "SESSION_MISMATCH";
                    }
                }
            }
        }
        return null;
    }

    /**
     * Validates optional {@code pairId} and {@code epoch} string arguments against the active
     * Watch session using case-sensitive string comparison.
     */
    static String validateOptionalWatchSessionStrings(
            String reqPair,
            String reqEpoch,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (!connected || currentPair == null || currentEpoch == null) {
            return "WATCH_NOT_CONNECTED";
        }
        if (reqPair != null
                && (!BridgeCodecSupport.isCanonicalUuid(reqPair) || !reqPair.equals(currentPair))) {
            return "SESSION_MISMATCH";
        }
        if (reqEpoch != null
                && (!BridgeCodecSupport.isCanonicalUuid(reqEpoch)
                        || !reqEpoch.equals(currentEpoch.toString()))) {
            return "SESSION_MISMATCH";
        }
        return null;
    }

    /**
     * Validates optional {@code pairId} and {@code epoch} arguments for offline-capable endpoints,
     * using case-insensitive UUID comparison when connected and returning {@code INVALID_ARGUMENT}
     * for malformed values while offline.
     */
    @SuppressWarnings("deprecation")
    static String validateOptionalSessionAllowingOffline(
            Bundle data,
            boolean connected,
            String currentPair,
            UUID currentEpoch) {
        if (data == null) {
            return null;
        }
        if (data.containsKey("pairId")) {
            Object rawPair = data.get("pairId");
            if (rawPair != null) {
                if (!(rawPair instanceof String reqPair) || !BridgeCodecSupport.isCanonicalUuid(reqPair)) {
                    return connected ? "SESSION_MISMATCH" : "INVALID_ARGUMENT";
                }
                if (connected && currentPair != null && !reqPair.equalsIgnoreCase(currentPair)) {
                    return "SESSION_MISMATCH";
                }
            }
        }
        if (data.containsKey("epoch")) {
            Object rawEpoch = data.get("epoch");
            if (rawEpoch != null) {
                if (!(rawEpoch instanceof String reqEpoch) || !BridgeCodecSupport.isCanonicalUuid(reqEpoch)) {
                    return connected ? "SESSION_MISMATCH" : "INVALID_ARGUMENT";
                }
                if (connected && currentEpoch != null && !reqEpoch.equalsIgnoreCase(currentEpoch.toString())) {
                    return "SESSION_MISMATCH";
                }
            }
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    static Long readOptionalLongArg(Bundle data, String key) {
        if (data == null) {
            return null;
        }
        Object raw = data.get(key);
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Integer i) {
            return Long.valueOf(i.longValue());
        }
        return null;
    }

    static <T> T queryLiveDomain(LiveDomainQuery<T> query) {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        if (!dispatcher.isConnected()) {
            return null;
        }
        String activePairText = OperationalWatchService.currentPairing();
        UUID activeEpoch = OperationalWatchService.readyEpoch();
        if (activePairText == null || activeEpoch == null) {
            return null;
        }
        try {
            return query.query(dispatcher, UUID.fromString(activePairText), activeEpoch);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
