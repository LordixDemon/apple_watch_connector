package dev.applewatchandroid.bridge;

import java.util.Set;

/**
 * The NetworkRelay route selected by the watchOS 26.2 IDS service-connector
 * path.
 *
 * <p>The two service connectors listen on wildcard IPv6 addresses over the
 * NetworkRelay interface subtype. Modern watchOS uses Class D and the cloud
 * connector for control; watchOS 6-8 legacy S3 peers are switched to Class C
 * when configured by the runtime. Local-delivery data derives Class C or D
 * from the exact UTun identifier and uses the cloud connector only for a
 * {@code Cloud} name.</p>
 */
final class IdsIpsecServiceRoute {
    static final int NETWORK_RELAY_INTERFACE_SUBTYPE =
            0x1389;
    static final int NORMAL_LISTENER_PORT =
            61314;
    static final int CLOUD_LISTENER_PORT =
            61315;
    static final int NETWORK_RELAY_CLASS_C =
            3;
    static final int NETWORK_RELAY_CLASS_D =
            4;
    static final int TRAFFIC_CLASS =
            900;
    static final String CONTROL_SERVICE =
            "ids-control-channel";

    enum Connector {
        NORMAL,
        CLOUD
    }

    final String service;
    final Connector connector;
    final int listenerPort;
    final int networkRelayDataClass;
    final boolean allowsQuickRelay;
    final boolean dedicatedService;

    private IdsIpsecServiceRoute(
            String service,
            Connector connector,
            int listenerPort,
            int networkRelayDataClass,
            boolean allowsQuickRelay,
            boolean dedicatedService) {
        this.service =
                service;
        this.connector =
                connector;
        this.listenerPort =
                listenerPort;
        this.networkRelayDataClass =
                networkRelayDataClass;
        this.allowsQuickRelay =
                allowsQuickRelay;
        this.dedicatedService =
                dedicatedService;
    }

    static IdsIpsecServiceRoute control() {
        return controlForClass(NETWORK_RELAY_CLASS_D);
    }

    /**
     * Control on the requested NetworkRelay data class. watchOS 10.3.1 and
     * newer accept the modern Class-D cloud connector; older watchOS S3
     * implementations may only accept the control channel on Class C.
     */
    static IdsIpsecServiceRoute controlForClass(int networkRelayDataClass) {
        if (networkRelayDataClass != NETWORK_RELAY_CLASS_C
                && networkRelayDataClass != NETWORK_RELAY_CLASS_D) {
            throw new IllegalArgumentException(
                    "IDS control route requires Class C or Class D");
        }
        return new IdsIpsecServiceRoute(
                CONTROL_SERVICE,
                Connector.CLOUD,
                CLOUD_LISTENER_PORT,
                networkRelayDataClass,
                true,
                false);
    }

    static boolean isControlRoute(IdsIpsecServiceRoute route) {
        return route != null
                && CONTROL_SERVICE.equals(route.service)
                && route.connector == Connector.CLOUD
                && route.listenerPort == CLOUD_LISTENER_PORT
                && (route.networkRelayDataClass == NETWORK_RELAY_CLASS_C
                || route.networkRelayDataClass == NETWORK_RELAY_CLASS_D)
                && route.allowsQuickRelay
                && !route.dedicatedService;
    }

    static int networkRelayClass(OrdinaryIkeAuth.DataClass dataClass) {
        if (dataClass == OrdinaryIkeAuth.DataClass.CLASS_C) {
            return NETWORK_RELAY_CLASS_C;
        }
        if (dataClass == OrdinaryIkeAuth.DataClass.CLASS_D) {
            return NETWORK_RELAY_CLASS_D;
        }
        throw new IllegalArgumentException(
                "IDS route has no Class C/D NetworkRelay mapping");
    }

    static IdsIpsecServiceRoute dedicatedService(
            IdsServiceConnectorName service,
            Connector connector,
            int networkRelayDataClass) {
        if (service == null || connector == null) {
            throw new IllegalArgumentException(
                    "Dedicated IDS IPsec route requires canonical service and connector");
        }
        if (networkRelayDataClass != NETWORK_RELAY_CLASS_C
                && networkRelayDataClass != NETWORK_RELAY_CLASS_D) {
            throw new IllegalArgumentException(
                    "Dedicated IDS IPsec route requires Class C or Class D");
        }
        boolean cloud = connector == Connector.CLOUD;
        return new IdsIpsecServiceRoute(
                service.encode(),
                connector,
                cloud ? CLOUD_LISTENER_PORT : NORMAL_LISTENER_PORT,
                networkRelayDataClass,
                cloud,
                true);
    }

    static IdsIpsecServiceRoute localDelivery(
            IdsServiceConnectorName service) {
        if (service == null
                || !service.isLocalDelivery()) {
            throw new IllegalArgumentException(
                    "IDS IPsec data route requires localdelivery");
        }
        boolean ordinary =
                IdsUtunConnectionName
                        .isDefaultPairedIpsecIdentifier(
                                service.name);
        boolean cloud =
                IdsUtunConnectionName
                        .isDefaultPairedCloudIdentifier(
                                service.name);
        if (!ordinary
                && !cloud) {
            throw new IllegalArgumentException(
                    "Unknown default-paired IDS UTun identifier");
        }

        int dataClass;
        if (service.name.endsWith(
                "-C")) {
            dataClass =
                    NETWORK_RELAY_CLASS_C;
        } else if (service.name.endsWith(
                "-D")
                || service.name.endsWith(
                        "-D-"
                                + IdsUtunConnectionName
                                        .RELAY_IDENTIFIER)) {
            dataClass =
                    NETWORK_RELAY_CLASS_D;
        } else {
            throw new IllegalArgumentException(
                    "IDS UTun identifier has no proven C/D route");
        }

        return new IdsIpsecServiceRoute(
                service.encode(),
                cloud
                        ? Connector.CLOUD
                        : Connector.NORMAL,
                cloud
                        ? CLOUD_LISTENER_PORT
                        : NORMAL_LISTENER_PORT,
                dataClass,
                cloud,
                false);
    }

    static Set<Integer> listenerPorts() {
        return Set.of(
                NORMAL_LISTENER_PORT,
                CLOUD_LISTENER_PORT);
    }
}
