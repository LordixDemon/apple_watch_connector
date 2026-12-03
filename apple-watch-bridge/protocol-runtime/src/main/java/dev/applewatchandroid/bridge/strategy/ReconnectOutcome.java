package dev.applewatchandroid.bridge.strategy;

import dev.applewatchandroid.bridge.spi.IdsLinkKind;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;

/**
 * Public, secret-free outcome of a saved-pair reconnection attempt by a {@link PairingStrategy}.
 */
public record ReconnectOutcome(
        PairingStrategyId strategyId,
        IdsLinkKind idsLinkKind,
        boolean reconnected,
        boolean setupOnly,
        String detail,
        String nanoRegistryProbeStatus,
        boolean watchPropertiesObserved) {

    public ReconnectOutcome(
            PairingStrategyId strategyId,
            IdsLinkKind idsLinkKind,
            boolean reconnected,
            boolean setupOnly,
            String detail) {
        this(strategyId, idsLinkKind, reconnected, setupOnly, detail, null, false);
    }

    public ReconnectOutcome {
        if (strategyId == null) {
            throw new IllegalArgumentException("ReconnectOutcome requires a strategyId");
        }
        detail = detail == null ? "" : detail;
    }

    public static ReconnectOutcome success(PairingStrategyId strategyId, IdsLinkKind linkKind, String detail) {
        return new ReconnectOutcome(strategyId, linkKind, true, false, detail, null, false);
    }

    public static ReconnectOutcome success(
            PairingStrategyId strategyId,
            IdsLinkKind linkKind,
            String detail,
            String nanoRegistryProbeStatus,
            boolean watchPropertiesObserved) {
        return new ReconnectOutcome(
                strategyId, linkKind, true, false, detail, nanoRegistryProbeStatus, watchPropertiesObserved);
    }

    public static ReconnectOutcome failed(PairingStrategyId strategyId, IdsLinkKind linkKind, String detail) {
        return new ReconnectOutcome(strategyId, linkKind, false, false, detail, null, false);
    }

    public static ReconnectOutcome failed(
            PairingStrategyId strategyId,
            IdsLinkKind linkKind,
            String detail,
            String nanoRegistryProbeStatus,
            boolean watchPropertiesObserved) {
        return new ReconnectOutcome(
                strategyId, linkKind, false, false, detail, nanoRegistryProbeStatus, watchPropertiesObserved);
    }

    public static ReconnectOutcome peerSetupOnly(PairingStrategyId strategyId, String detail) {
        return new ReconnectOutcome(strategyId, null, false, true, detail, null, false);
    }
}
