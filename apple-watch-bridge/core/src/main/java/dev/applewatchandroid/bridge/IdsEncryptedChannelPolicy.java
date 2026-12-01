package dev.applewatchandroid.bridge;

import java.util.Objects;

/**
 * Modular, strictly opt-in admission policy for dedicated encrypted IDS service-connector
 * channels outside the default {@code idstest/localdelivery} UTun lanes.
 *
 * <p>{@link #PRODUCTION_DEFAULT} rejects every non-{@code localdelivery} connector (returns
 * {@code null}), preserving 100% bit-for-bit identical default production IDS routing.</p>
 */
@FunctionalInterface
interface IdsEncryptedChannelPolicy {
    String AIRTRAFFIC_SERVICE = "com.apple.private.alloy.airtraffic";

    enum FramingMode {
        /** Standard IDS socket-pair framing with Handshake + command/length frames. */
        SOCKET_PAIR,
        /** Direct raw TCP payload bytes above the single NWSC prelude (no socket-pair framing). */
        RAW_STREAM
    }

    enum ConnectorDirection {
        /** Open an outgoing NWSC connector immediately once Type-6 Setup establishes. */
        ACTIVE_OR_PASSIVE,
        /** Wait for the peer's incoming NWSC connector rather than racing an outgoing SYN. */
        PASSIVE_AWAIT_PEER
    }

    record ChannelSpec(
            IdsIpsecServiceRoute route,
            FramingMode framingMode,
            ConnectorDirection direction,
            boolean allowSupersedeOnReSetup,
            boolean requireControlReady
    ) {
        public ChannelSpec {
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(framingMode, "framingMode");
            Objects.requireNonNull(direction, "direction");
            if (!route.dedicatedService) {
                throw new IllegalArgumentException("Opt-in channel spec requires a dedicated service route");
            }
        }
    }

    /** Default fail-closed production policy: admits no extra connectors. */
    IdsEncryptedChannelPolicy PRODUCTION_DEFAULT = name -> null;

    /**
     * Returns an explicit {@link ChannelSpec} if {@code connectorName} is opted in, or
     * {@code null} to fall back to default fail-closed {@code localdelivery} routing.
     */
    ChannelSpec match(IdsServiceConnectorName connectorName);

    /**
     * Opt-in policy admitting Apple Watch AirTraffic media-sync channels
     * ({@code <account>/com.apple.private.alloy.airtraffic/<domain>}) as Class-C raw TCP
     * streams on the normal connector (port 61314) with clean supersession on secondary
     * {@code SetupEncryptedChannel}.
     */
    static IdsEncryptedChannelPolicy airTraffic() {
        return connectorName -> {
            if (connectorName == null || !AIRTRAFFIC_SERVICE.equals(connectorName.service)) {
                return null;
            }
            IdsIpsecServiceRoute route = IdsIpsecServiceRoute.dedicatedService(
                    connectorName,
                    IdsIpsecServiceRoute.Connector.NORMAL,
                    IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C);
            return new ChannelSpec(
                    route,
                    FramingMode.RAW_STREAM,
                    ConnectorDirection.PASSIVE_AWAIT_PEER,
                    true,
                    true);
        };
    }

    /** Composes multiple policies in order; the first non-null match wins. */
    static IdsEncryptedChannelPolicy composite(IdsEncryptedChannelPolicy... policies) {
        if (policies == null || policies.length == 0) {
            return PRODUCTION_DEFAULT;
        }
        IdsEncryptedChannelPolicy[] copy = policies.clone();
        return connectorName -> {
            for (IdsEncryptedChannelPolicy policy : copy) {
                if (policy == null) continue;
                ChannelSpec spec = policy.match(connectorName);
                if (spec != null) return spec;
            }
            return null;
        };
    }
}
