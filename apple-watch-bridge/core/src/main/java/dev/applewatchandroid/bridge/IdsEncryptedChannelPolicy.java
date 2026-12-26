package dev.applewatchandroid.bridge;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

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
    String APPCONDUIT_SERVICE = "com.apple.private.alloy.appconduit.v2";
    String APPCONDUIT_LEGACY_SERVICE = "com.apple.private.alloy.appconduit";

    static boolean isAppConduitService(String service) {
        return APPCONDUIT_SERVICE.equals(service)
                || APPCONDUIT_LEGACY_SERVICE.equals(service);
    }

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
            Set<OrdinaryIkeAuth.DataClass> allowedDataClasses,
            FramingMode framingMode,
            ConnectorDirection direction,
            boolean allowSupersedeOnReSetup,
            boolean requireControlReady
    ) {
        public ChannelSpec {
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(allowedDataClasses, "allowedDataClasses");
            Objects.requireNonNull(framingMode, "framingMode");
            Objects.requireNonNull(direction, "direction");
            if (!route.dedicatedService) {
                throw new IllegalArgumentException("Opt-in channel spec requires a dedicated service route");
            }
            if (allowedDataClasses.isEmpty()) {
                throw new IllegalArgumentException("Opt-in channel spec requires at least one allowed data class");
            }
            OrdinaryIkeAuth.DataClass defaultClass = IdsServiceConnectorCoordinator.dataClass(route);
            EnumSet<OrdinaryIkeAuth.DataClass> copy = EnumSet.copyOf(allowedDataClasses);
            if (!copy.contains(defaultClass)) {
                throw new IllegalArgumentException("Allowed data classes must include the spec's default route class");
            }
            allowedDataClasses = Set.copyOf(copy);
        }

        ChannelSpec(
                IdsIpsecServiceRoute route,
                FramingMode framingMode,
                ConnectorDirection direction,
                boolean allowSupersedeOnReSetup,
                boolean requireControlReady) {
            this(
                    route,
                    Set.of(IdsServiceConnectorCoordinator.dataClass(Objects.requireNonNull(route, "route"))),
                    framingMode,
                    direction,
                    allowSupersedeOnReSetup,
                    requireControlReady);
        }

        boolean admitsDataClass(OrdinaryIkeAuth.DataClass dataClass) {
            return dataClass != null && allowedDataClasses.contains(dataClass);
        }

        IdsIpsecServiceRoute routeForDataClass(
                IdsServiceConnectorName connectorName,
                OrdinaryIkeAuth.DataClass dataClass) {
            if (connectorName == null || !admitsDataClass(dataClass)) {
                return null;
            }
            if (IdsServiceConnectorCoordinator.dataClass(route) == dataClass
                    && route.service.equals(connectorName.encode())) {
                return route;
            }
            int relayClass = dataClass == OrdinaryIkeAuth.DataClass.CLASS_C
                    ? IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C
                    : IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D;
            return IdsIpsecServiceRoute.dedicatedService(connectorName, route.connector, relayClass);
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
     * Opt-in policy admitting Apple Watch AirTraffic channels
     * ({@code <account>/com.apple.private.alloy.airtraffic/<domain>}) as raw TCP streams
     * on the normal connector (port 61314) across Class-C (media sync) and Class-D
     * (account / FairPlay keybag handoff), with clean supersession on secondary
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
                    EnumSet.of(OrdinaryIkeAuth.DataClass.CLASS_C, OrdinaryIkeAuth.DataClass.CLASS_D),
                    FramingMode.RAW_STREAM,
                    ConnectorDirection.PASSIVE_AWAIT_PEER,
                    true,
                    true);
        };
    }

    /**
     * Opt-in policy admitting Apple Watch AppConduit raw-stream install channels
     * ({@code <account>/com.apple.private.alloy.appconduit.v2/<domain>} and legacy
     * {@code <account>/com.apple.private.alloy.appconduit/<domain>}) on the normal
     * connector (port 61314) across Class-D (default) and Class-C, supporting active
     * phone-initiated or passive peer-initiated connectors and clean supersession on re-setup.
     */
    static IdsEncryptedChannelPolicy appConduit() {
        return connectorName -> {
            if (connectorName == null || !isAppConduitService(connectorName.service)) {
                return null;
            }
            IdsIpsecServiceRoute route = IdsIpsecServiceRoute.dedicatedService(
                    connectorName,
                    IdsIpsecServiceRoute.Connector.NORMAL,
                    IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_D);
            return new ChannelSpec(
                    route,
                    EnumSet.of(OrdinaryIkeAuth.DataClass.CLASS_C, OrdinaryIkeAuth.DataClass.CLASS_D),
                    FramingMode.RAW_STREAM,
                    ConnectorDirection.ACTIVE_OR_PASSIVE,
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
