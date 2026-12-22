package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public final class IdsBootstrapAndRouteTest {

    // --- IdsBootstrapStateTest ---

    @Test
    public void deferredControlStartsOnlyAfterBothBarriers() {
        IdsBootstrapState state = new IdsBootstrapState();
        assertEquals(IdsBootstrapState.Action.NONE, state.beginDeferredControl());
        assertEquals(IdsBootstrapState.Action.NONE, state.pollDeferredControl(false, false));
        assertEquals(IdsBootstrapState.Action.NONE, state.pollDeferredControl(true, false));
        assertEquals(IdsBootstrapState.Action.NONE, state.pollDeferredControl(false, true));
        assertEquals(IdsBootstrapState.Action.START_CONTROL, state.pollDeferredControl(true, true));
        assertEquals(IdsBootstrapState.Action.NONE, state.pollDeferredControl(true, true));
    }


    @Test
    public void deferredControlGraceReleasesWithoutClassA() {
        IdsBootstrapState state = new IdsBootstrapState();
        assertEquals(IdsBootstrapState.Action.NONE, state.beginDeferredControl());
        assertEquals(IdsBootstrapState.Action.NONE,
                state.pollDeferredControl(false, false, false));
        assertEquals(IdsBootstrapState.Action.NONE,
                state.pollDeferredControl(true, false, false));
        assertEquals(IdsBootstrapState.Action.START_CONTROL,
                state.pollDeferredControl(true, false, true));
        assertEquals(IdsBootstrapState.Action.NONE,
                state.pollDeferredControl(true, false, true));
    }

    @Test
        public void controlClassDAndClassCAdvanceExactlyOnce() {
            IdsBootstrapState state =
                    new IdsBootstrapState();
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.START_CONTROL,
                    state.begin());
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_C,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classDConnector()));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classCConnector()));
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classDConnector()));
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classCConnector()));
            assertTrue(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Phase.READY,
                    state.phase());
        }

    @Test
        public void liveHardwareSequenceTest() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(IdsBootstrapState.Action.START_CONTROL, state.begin());
            assertEquals(IdsBootstrapState.Action.START_CLASS_D, state.observe(IdsModernSessionCoordinator.EventType.CONTROL_READY, "control"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED, "nano-class-c"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED, "UTunDelivery-Default-Default-C"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED, "UTunDelivery-Default-Sync-C"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED, "UTunDelivery-Default-Default-D"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED, "UTunDelivery-Default-Sync-D"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED, "nano-class-c"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED, "UTunDelivery-Default-Default-C"));
            assertEquals(IdsBootstrapState.Action.NONE, state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED, "UTunDelivery-Default-Sync-C"));
            IdsBootstrapState.Action action = state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED, "UTunDelivery-Default-Default-D");
            System.out.println("LIVE ACTION ON D HANDSHAKE: " + action + " ready=" + state.ready());
            assertEquals(IdsBootstrapState.Action.READY, action);
        }

    @Test
        public void pairedReconnectStartsClassDSetupOnAttachWithHello() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(IdsBootstrapState.Action.START_CLASS_D, state.beginPairedListenImmediately());
            assertEquals(IdsBootstrapState.Phase.CLASS_D_OPENING, state.phase());
            assertEquals(IdsBootstrapState.Action.NONE, state.onLinkDirectorReady());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedKeyProbeCompleted());
            assertFalse(state.ready());
        }

    @Test
        public void pairedPolicyTimeoutRecoversControlOnceAfterFourKeyReceipts() {
            IdsBootstrapState state = new IdsBootstrapState();
            state.beginPairedListenImmediately();
            assertEquals(IdsBootstrapState.Action.START_KEY_PROBE, state.onPairedLanePolicyRejection());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedLanePolicyRejection());
            for (int i = 0; i < 3; i++) {
                assertEquals(IdsBootstrapState.Action.NONE, state.onPairedKeyProbeCompleted());
            }
            assertEquals(IdsBootstrapState.Action.START_CONTROL, state.onPairedKeyProbeCompleted());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedKeyProbeCompleted());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedLanePolicyRejection());
            assertFalse(state.ready());
            state.observe(IdsModernSessionCoordinator.EventType.CONTROL_READY, "control");
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedLanePolicyRejection());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedKeyProbeCompleted());
        }

    @Test
        public void freshPairingPolicyRejectionDoesNotStartPairedRecovery() {
            IdsBootstrapState state = new IdsBootstrapState();
            state.begin();
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedLanePolicyRejection());
            assertEquals(IdsBootstrapState.Action.NONE, state.onPairedKeyProbeCompleted());
        }

    @Test
        public void duplicatesAndUnrelatedEventsAreIdempotent() {
            IdsBootstrapState state =
                    readyState();
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classDConnector()));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .PROTOBUF_RECEIVED,
                            "unrelated"));
            assertTrue(
                    state.ready());
        }

    @Test
        public void watchClassCBeforeClassDStillWaitsForBothLanes() {
            IdsBootstrapState state =
                    new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CONTROL,
                    state.begin());
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classCConnector()));
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classDConnector()));
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classCConnector()));
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classDConnector()));
            assertTrue(
                    state.ready());
        }

    @Test
        public void defaultDefaultCJoinIsNotClassD() {
            IdsBootstrapState state =
                    new IdsBootstrapState();
            state.begin();
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            "idstest/localdelivery/"
                                    + IdsUtunConnectionName.defaultPaired(
                                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                                            IdsUtunConnectionName.PROTECTION_CLASS_C)));
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .DATA_CHANNEL_JOINED,
                            classDConnector()));
            assertFalse(
                    state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            "idstest/localdelivery/"
                                    + IdsUtunConnectionName.defaultPaired(
                                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                                            IdsUtunConnectionName.PROTECTION_CLASS_C)));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classDConnector()));
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType
                                    .HANDSHAKE_RECEIVED,
                            classCConnector()));
            assertTrue(
                    state.ready());
        }

    @Test
        public void outOfOrderAndClosedUseFailClosedSemantics() {
            IdsBootstrapState state =
                    new IdsBootstrapState();
            state.begin();
            // Out-of-order Class-C before Class-D is accepted without throwing
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                            classCConnector()));

            state.close();
            assertThrows(
                    IllegalStateException.class,
                    state::begin);
            assertThrows(
                    IllegalStateException.class,
                    () -> state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
        }

    @Test
        public void policyRejectionStopsOnlyTheRequiredMissingBootstrapLane() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CONTROL,
                    state.beginPaired());
            assertFalse(state.requiredLaneRejected(classDConnector()));
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertTrue(state.requiredLaneRejected(classDConnector()));
            assertFalse(state.requiredLaneRejected(classCConnector()));
            assertFalse(state.requiredLaneRejected("unrelated"));
            state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classDConnector());
            assertFalse(state.requiredLaneRejected(classDConnector()));
            assertTrue(state.requiredLaneRejected(classCConnector()));
            state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classCConnector());
            assertFalse(state.requiredLaneRejected(classCConnector()));
        }

    @Test
        public void resumedUrgentJoinsStillWaitForFreshSocketHandshakes() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    openPairedAfterControlHello(state));
            state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classDConnector());
            state.observe(IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classCConnector());
            assertFalse(state.ready());
            state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                    classCConnector());
            assertFalse(state.ready());
            assertEquals(IdsBootstrapState.Action.READY,
                    state.observe(IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                            classDConnector()));
        }

    @Test
        public void beginPairedStartsControlBeforeClassDAndAcceptsConcreteLanes() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CONTROL,
                    state.beginPaired());
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.CONTROL_READY,
                            IdsIpsecServiceRoute.CONTROL_SERVICE));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                            "UTunDelivery-Default-Default-C"));
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                            "UTunDelivery-Default-Default-D"));
            assertFalse(state.ready());
            assertEquals(
                    IdsBootstrapState.Action.NONE,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                            "UTunDelivery-Default-Default-C"));
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                            "UTunDelivery-Default-Default-D"));
            assertTrue(state.ready());
            assertEquals(
                    IdsBootstrapState.Phase.READY,
                    state.phase());
        }

    @Test
        public void concreteUtunHandshakesWithoutNanoAliasesSatisfyReady() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    openPairedAfterControlHello(state));
            state.observe(
                    IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    "UTunDelivery-Default-Sync-D");
            state.observe(
                    IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    "UTunDelivery-Default-Sync-C");
            assertFalse(state.ready());
            state.observe(
                    IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                    "UTunDelivery-Default-Sync-D");
            assertFalse(state.ready());
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                            "UTunDelivery-Default-Sync-C"));
            assertTrue(state.ready());
        }

    @Test
        public void directAlloyLanesOnReconnectSatisfyReadyImmediatelyWithoutLegacyHandshake() {
            IdsBootstrapState state = new IdsBootstrapState();
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_D,
                    openPairedAfterControlHello(state));
            // Watch connects directly with com.apple.private.alloy.bluetoothregistry (Class D)
            assertEquals(
                    IdsBootstrapState.Action.START_CLASS_C,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                            NanoRegistryPropertyCodec.CLASS_D_SERVICE));
            assertFalse(state.ready());
            // Watch connects directly with com.apple.private.alloy.bluetoothregistryclassc (Class C)
            assertEquals(
                    IdsBootstrapState.Action.READY,
                    state.observe(
                            IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                            NanoRegistryPropertyCodec.CLASS_C_SERVICE));
            assertTrue(state.ready());
            assertEquals(IdsBootstrapState.Phase.READY, state.phase());
        }

    private static IdsBootstrapState.Action openPairedAfterControlHello(
                IdsBootstrapState state) {
            assertEquals(
                    IdsBootstrapState.Action.START_CONTROL,
                    state.beginPaired());
            return state.observe(
                    IdsModernSessionCoordinator.EventType.CONTROL_READY,
                    IdsIpsecServiceRoute.CONTROL_SERVICE);
        }

    private static IdsBootstrapState readyState() {
            IdsBootstrapState state =
                    new IdsBootstrapState();
            state.begin();
            state.observe(
                    IdsModernSessionCoordinator.EventType.CONTROL_READY,
                    IdsIpsecServiceRoute.CONTROL_SERVICE);
            state.observe(
                    IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classDConnector());
            state.observe(
                    IdsModernSessionCoordinator.EventType.DATA_CHANNEL_JOINED,
                    classCConnector());
            state.observe(
                    IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                    classDConnector());
            state.observe(
                    IdsModernSessionCoordinator.EventType.HANDSHAKE_RECEIVED,
                    classCConnector());
            return state;
        }

    private static String classDConnector() {
            return NanoRegistryInitialIdsRoute
                    .classDSetup()
                    .serviceConnectorName
                    .encode();
        }

    private static String classCConnector() {
            return NanoRegistryInitialIdsRoute
                    .classCProperties()
                    .serviceConnectorName
                    .encode();
        }

    // --- IdsApplicationRouteTest ---

    @Test
        public void testApplicationRoutes() {
            IdsApplicationRoute bulletinRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.BULLETIN_DISTRIBUTOR_SERVICE);
            assertNotNull(bulletinRoute);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, bulletinRoute.idsProtectionClass);

            IdsApplicationRoute findMyRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.FIND_MY_LOCAL_SERVICE);
            assertNotNull(findMyRoute);
            assertEquals("com.apple.private.alloy.findmylocaldevice", findMyRoute.topic);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, findMyRoute.idsProtectionClass);

            IdsApplicationRoute healthRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.HEALTH_SYNC_SERVICE);
            assertNotNull(healthRoute);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, healthRoute.idsProtectionClass);

            IdsApplicationRoute telephonyRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.TELEPHONY_SERVICE);
            assertNotNull(telephonyRoute);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, telephonyRoute.idsProtectionClass);

            IdsApplicationRoute prefRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.PREFERENCE_SYNC_SERVICE);
            assertNotNull(prefRoute);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, prefRoute.idsProtectionClass);

            IdsApplicationRoute pairedSyncRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.PAIRED_SYNC_SERVICE);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C,
                    pairedSyncRoute.idsProtectionClass);

            IdsApplicationRoute bulletinSettingsRoute =
                    IdsApplicationRoute.forTopic(IdsApplicationRoute.BULLETIN_SETTINGS_SERVICE);
            assertNotNull(bulletinSettingsRoute);
            assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_D, bulletinSettingsRoute.idsProtectionClass);
        }

    // --- IdsIpsecServiceRouteTest ---

    @Test
        public void controlUsesCloudListenerButAlwaysClassD() {
            IdsIpsecServiceRoute route =
                    IdsIpsecServiceRoute.control();

            assertEquals(
                    IdsIpsecServiceRoute.CONTROL_SERVICE,
                    route.service);
            assertEquals(
                    IdsIpsecServiceRoute.Connector.CLOUD,
                    route.connector);
            assertEquals(
                    61315,
                    route.listenerPort);
            assertEquals(
                    4,
                    route.networkRelayDataClass);
            assertTrue(
                    route.allowsQuickRelay);
            assertEquals(
                    0x1389,
                    IdsIpsecServiceRoute
                            .NETWORK_RELAY_INTERFACE_SUBTYPE);
            assertEquals(
                    900,
                    IdsIpsecServiceRoute.TRAFFIC_CLASS);
        }

    @Test
        public void controlCanUseClassCForOlderWatchOs() {
            IdsIpsecServiceRoute route =
                    IdsIpsecServiceRoute.controlForClass(
                            IdsIpsecServiceRoute.NETWORK_RELAY_CLASS_C);
            assertEquals(
                    IdsIpsecServiceRoute.CONTROL_SERVICE,
                    route.service);
            assertEquals(
                    IdsIpsecServiceRoute.Connector.CLOUD,
                    route.connector);
            assertEquals(
                    61315,
                    route.listenerPort);
            assertEquals(
                    3,
                    route.networkRelayDataClass);
            assertTrue(IdsIpsecServiceRoute.isControlRoute(route));
            assertEquals(
                    route,
                    IdsServiceConnectorCoordinator.requireCanonicalRoute(route));
        }

    @Test
        public void ordinaryLocalDeliveryUsesNormalPortAndNameClass() {
            IdsIpsecServiceRoute classC =
                    route(
                            IdsUtunConnectionName
                                    .defaultPaired(
                                            IdsUtunConnectionName
                                                    .PRIORITY_DEFAULT,
                                            IdsUtunConnectionName
                                                    .PROTECTION_CLASS_C));
            assertEquals(
                    IdsIpsecServiceRoute.Connector.NORMAL,
                    classC.connector);
            assertEquals(
                    61314,
                    classC.listenerPort);
            assertEquals(
                    3,
                    classC.networkRelayDataClass);
            assertFalse(
                    classC.allowsQuickRelay);

            IdsIpsecServiceRoute classD =
                    route(
                            IdsUtunConnectionName
                                    .defaultPaired(
                                            IdsUtunConnectionName
                                                    .PRIORITY_SYNC,
                                            IdsUtunConnectionName
                                                    .PROTECTION_CLASS_D));
            assertEquals(
                    61314,
                    classD.listenerPort);
            assertEquals(
                    4,
                    classD.networkRelayDataClass);

            IdsIpsecServiceRoute relay =
                    route(
                            IdsUtunConnectionName
                                    .defaultPairedRelay());
            assertEquals(
                    IdsIpsecServiceRoute.Connector.NORMAL,
                    relay.connector);
            assertEquals(
                    4,
                    relay.networkRelayDataClass);
        }

    @Test
        public void cloudLocalDeliveryUsesCloudPortAndRetainsNameClass() {
            IdsIpsecServiceRoute classC =
                    route(
                            IdsUtunConnectionName
                                    .defaultPairedCloud(
                                            IdsUtunConnectionName
                                                    .PRIORITY_URGENT,
                                            IdsUtunConnectionName
                                                    .PROTECTION_CLASS_C));
            assertEquals(
                    IdsIpsecServiceRoute.Connector.CLOUD,
                    classC.connector);
            assertEquals(
                    61315,
                    classC.listenerPort);
            assertEquals(
                    3,
                    classC.networkRelayDataClass);
            assertTrue(
                    classC.allowsQuickRelay);

            IdsIpsecServiceRoute classD =
                    route(
                            IdsUtunConnectionName
                                    .defaultPairedCloud(
                                            IdsUtunConnectionName
                                                    .PRIORITY_DEFAULT,
                                            IdsUtunConnectionName
                                                    .PROTECTION_CLASS_D));
            assertEquals(
                    61315,
                    classD.listenerPort);
            assertEquals(
                    4,
                    classD.networkRelayDataClass);
        }

    @Test
        public void onlyTwoWildcardListenerPortsAreRequired() {
            assertEquals(
                    Set.of(
                            61314,
                            61315),
                    IdsIpsecServiceRoute
                            .listenerPorts());
        }

    @Test
        public void unsupportedServiceOrIdentifierFailsClosed() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsIpsecServiceRoute
                            .localDelivery(
                                    IdsServiceConnectorName.of(
                                            "idstest",
                                            "other",
                                            "UTunDelivery-Default-Default-C")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> route(
                            "UTunDelivery-Default-Default"));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> route(
                            "UTunDelivery-Default-Default-C-extra"));
        }

    private static IdsIpsecServiceRoute route(
                String name) {
            return IdsIpsecServiceRoute
                    .localDelivery(
                            IdsServiceConnectorName
                                    .localDelivery(
                                            name));
        }

    // --- IdsNanoSetupPacerTest ---

    @Test
        public void handshakeBurstIsNotQuiet() {
            assertFalse(
                    IdsNanoSetupPacer.isErtmQuiet(
                            8));
            assertFalse(
                    IdsNanoSetupPacer.isErtmQuiet(
                            2));
            assertTrue(
                    IdsNanoSetupPacer.isErtmQuiet(
                            1));
            assertTrue(
                    IdsNanoSetupPacer.isErtmQuiet(
                            0));
        }

    @Test
        public void tcpUnaBlocksCheckEvenWhenErtmIsQuiet() {
            assertFalse(
                    IdsNanoSetupPacer.isTransportQuiet(
                            0,
                            117L));
            assertFalse(
                    IdsNanoSetupPacer.isTransportQuiet(
                            1,
                            9L));
            assertFalse(
                    IdsNanoSetupPacer.isTransportQuiet(
                            8,
                            0L));
            assertTrue(
                    IdsNanoSetupPacer.isTransportQuiet(
                            1,
                            0L));
            assertTrue(
                    IdsNanoSetupPacer.isTransportQuiet(
                            0,
                            0L));
            assertFalse(
                    IdsNanoSetupPacer.shouldSendCheck(
                            IdsNanoSetupPacer.isTransportQuiet(
                                    0,
                                    117L),
                            536L));
        }

    @Test
        public void quietWindowWithTcpUnaRetransmitsPayloadNotCheck() {
            assertFalse(
                    IdsNanoSetupPacer.shouldRetransmitTcpDuringHold(
                            false,
                            27L));
            assertFalse(
                    IdsNanoSetupPacer.shouldRetransmitTcpDuringHold(
                            true,
                            0L));
            assertTrue(
                    IdsNanoSetupPacer.shouldRetransmitTcpDuringHold(
                            true,
                            27L));
            assertTrue(
                    IdsNanoSetupPacer.shouldRetransmitTcpDuringHold(
                            true,
                            9L));
        }

    @Test
        public void checkSendsOnlyOnAQuietWindowAfterTheMinimumWait() {
            assertFalse(
                    IdsNanoSetupPacer.shouldSendCheck(
                            false,
                            10L));
            assertFalse(
                    IdsNanoSetupPacer.shouldSendCheck(
                            true,
                            10L));
            assertTrue(
                    IdsNanoSetupPacer.shouldSendCheck(
                            true,
                            IdsNanoSetupPacer.MIN_WAIT_MS));
            assertFalse(
                    IdsNanoSetupPacer.shouldSendCheck(
                            false,
                            421L));
            assertFalse(
                    IdsNanoSetupPacer.shouldSendCheck(
                            false,
                            8_000L));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsNanoSetupPacer.shouldSendCheck(
                            false,
                            -1L));
        }

    // --- IdsPairedReconnectPolicyTest ---

    @Test
        public void savedCredentialsResumeOnlyAnActivatedAuthenticatedSamePair() {
            var activated = PairingSessionRecord.DurableState.ACTIVATION_CONFIRMED;
            assertTrue(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(activated, true, false, true, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(null, true, false, true, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(
                    PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED, true, false, true, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(activated, false, false, true, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(activated, true, true, true, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(activated, true, false, false, true));
            assertFalse(IdsPairedReconnectPolicy.allowSavedDeviceInfoForPostCommit(activated, true, false, true, false));
        }

    @Test
        public void interruptedSetupRenegotiatesControlEvenAfterPreviouslyReadyData() {
            assertFalse(IdsPairedReconnectPolicy.usePairedDataBootstrap(null));
            assertFalse(IdsPairedReconnectPolicy.usePairedDataBootstrap(
                    PairingSessionRecord.DurableState.IDS_CONTROL_READY));
            assertFalse(IdsPairedReconnectPolicy.usePairedDataBootstrap(
                    PairingSessionRecord.DurableState.IDS_DATA_READY));
            assertFalse(IdsPairedReconnectPolicy.usePairedDataBootstrap(
                    PairingSessionRecord.DurableState.READY_TO_COMMIT_IS_PAIRED));
            assertTrue(IdsPairedReconnectPolicy.usePairedDataBootstrap(
                    PairingSessionRecord.DurableState.IS_PAIRED_COMMITTED));
        }

    @Test
        public void pairingServiceCannotBeUsedAsNormalLinkFallback() {
            org.junit.Assert.assertEquals(IdsPairedReconnectPolicy.AdvertisedMode.SETUP_ONLY,
                    IdsPairedReconnectPolicy.advertisedMode(java.util.List.of(1)));
            org.junit.Assert.assertEquals(IdsPairedReconnectPolicy.AdvertisedMode.NORMAL,
                    IdsPairedReconnectPolicy.advertisedMode(java.util.List.of(1, 2)));
            org.junit.Assert.assertEquals(IdsPairedReconnectPolicy.AdvertisedMode.UNSUPPORTED,
                    IdsPairedReconnectPolicy.advertisedMode(java.util.List.of()));
            // CONTROL_SILENCE_BOUNCE_MAX=0 since 0.2.298: bounce tore down an
            // already SYN-ACK'd Urgent-D before the 20s NWSC timer; policy now
            // waits for Watch control or a REJECTED_BY_POLICY instead.
            assertFalse(IdsPairedReconnectPolicy.allowControlSilenceBounce(0, false));
            assertFalse(IdsPairedReconnectPolicy.allowControlSilenceBounce(1, false));
            assertFalse(IdsPairedReconnectPolicy.allowControlSilenceBounce(2, false));
            assertFalse(IdsPairedReconnectPolicy.allowControlSilenceBounce(0, true));
        }

    @Test
        public void policyRejectNeverRetriesControlSyn() {
            assertFalse(
                    IdsPairedReconnectPolicy.allowReconnectAfterDisconnect(
                            true,
                            true,
                            true));
        }

    @Test
        public void bootstrapWithoutHelloDoesNotReconnect() {
            assertFalse(
                    IdsPairedReconnectPolicy.allowReconnectAfterDisconnect(
                            false,
                            false,
                            true));
        }

    @Test
        public void unpairedIdentityHoldDoesNotReconnect() {
            assertFalse(
                    IdsPairedReconnectPolicy.allowReconnectAfterDisconnect(
                            false,
                            true,
                            false));
        }

    @Test
        public void postCommitAfterHelloMayReconnect() {
            assertTrue(
                    IdsPairedReconnectPolicy.allowReconnectAfterDisconnect(
                            false,
                            true,
                            true));
        }

    // --- IdsSetupGuidReconcilerTest ---

    private static final String LOWER_GUID =
                "00112233-4455-6677-8899-aabbccddeeff";

    private static final String HIGHER_GUID =
                "f0112233-4455-6677-8899-aabbccddeeff";

    @Test
        public void freshRemoteRequestCreatesConnectionAndReciprocalSetup() {
            IdsSetupGuidReconciler.Decision decision =
                    IdsSetupGuidReconciler.reconcile(
                            null,
                            false,
                            setup(
                                    HIGHER_GUID,
                                    null));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .CREATE_FROM_REMOTE_AND_REPLY,
                    decision.action);
            assertTrue(
                    decision.sendSetupReply);
            assertTrue(
                    decision.adoptIncomingAddressPair);
            assertEquals(
                    IdsControlChannelCodec.DATA_PORT,
                    decision.incomingLocalPort);
            assertEquals(
                    49152,
                    decision.incomingRemotePort);
            assertTrue(
                    decision.completeSetup);
            assertFalse(
                    decision.sendClose);
        }

    @Test
        public void replyForCleanedConnectionIsIgnored() {
            IdsSetupGuidReconciler.Decision decision =
                    IdsSetupGuidReconciler.reconcile(
                            null,
                            false,
                            setup(
                                    HIGHER_GUID,
                                    LOWER_GUID));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .IGNORE_REPLY_TO_CLEANED_CONNECTION,
                    decision.action);
            assertFalse(
                    decision.completeSetup);
            assertFalse(
                    decision.sendSetupReply);
        }

    @Test
        public void replyMustNameTheCurrentLocalGuid() {
            IdsSetupGuidReconciler.Decision wrong =
                    IdsSetupGuidReconciler.reconcile(
                            LOWER_GUID,
                            false,
                            setup(
                                    HIGHER_GUID,
                                    HIGHER_GUID));
            IdsSetupGuidReconciler.Decision current =
                    IdsSetupGuidReconciler.reconcile(
                            LOWER_GUID,
                            false,
                            setup(
                                    HIGHER_GUID,
                                    LOWER_GUID));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .SEND_CLOSE_FOR_REMOTE_ATTEMPT,
                    wrong.action);
            assertTrue(
                    wrong.sendClose);
            assertFalse(
                    wrong.completeSetup);
            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .COMPLETE_LOCAL_INITIATED_SETUP,
                    current.action);
            assertTrue(
                    current.completeSetup);
            assertFalse(
                    current.adoptIncomingAddressPair);
        }

    @Test
        public void repeatedCurrentReplyDoesNotRestartEstablishedChannel() {
            IdsSetupGuidReconciler.Decision decision =
                    IdsSetupGuidReconciler.reconcile(
                            LOWER_GUID,
                            true,
                            setup(
                                    HIGHER_GUID,
                                    LOWER_GUID));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .IGNORE_REPEATED_CURRENT_SETUP,
                    decision.action);
            assertFalse(
                    decision.completeSetup);
            assertFalse(
                    decision.sendClose);
        }

    @Test
        public void newInitialRequestReplacesAnEstablishedStaleChannel() {
            IdsSetupGuidReconciler.Decision decision =
                    IdsSetupGuidReconciler.reconcile(
                            LOWER_GUID,
                            true,
                            setup(
                                    HIGHER_GUID,
                                    null));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .REPLACE_STALE_CONNECTION_AND_REPLY,
                    decision.action);
            assertTrue(
                    decision.replaceExisting);
            assertTrue(
                    decision.sendSetupReply);
            assertTrue(
                    decision.adoptIncomingAddressPair);
        }

    @Test
        public void smallerGuidWinsARealSimultaneousOpen() {
            IdsSetupGuidReconciler.Decision remoteWins =
                    IdsSetupGuidReconciler.reconcile(
                            HIGHER_GUID,
                            false,
                            setup(
                                    LOWER_GUID,
                                    null));
            IdsSetupGuidReconciler.Decision localWins =
                    IdsSetupGuidReconciler.reconcile(
                            LOWER_GUID,
                            false,
                            setup(
                                    HIGHER_GUID,
                                    null));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .COMPLETE_SIMULTANEOUS_REMOTE_WINS,
                    remoteWins.action);
            assertTrue(
                    remoteWins.adoptIncomingAddressPair);
            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .COMPLETE_SIMULTANEOUS_LOCAL_WINS,
                    localWins.action);
            assertFalse(
                    localWins.adoptIncomingAddressPair);
            assertFalse(
                    localWins.sendSetupReply);
        }

    @Test
        public void encryptedSetupUsesTheSameGuidArbitration() {
            IdsSetupGuidReconciler.Decision decision =
                    IdsSetupGuidReconciler.reconcile(
                            HIGHER_GUID,
                            false,
                            encryptedSetup(
                                    LOWER_GUID,
                                    null));

            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .COMPLETE_SIMULTANEOUS_REMOTE_WINS,
                    decision.action);
        }

    @Test
        public void localStateMustBeInternallyConsistent() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IdsSetupGuidReconciler.reconcile(
                            null,
                            true,
                            setup(
                                    HIGHER_GUID,
                                    null)));
            IdsSetupGuidReconciler.Decision upper =
                    IdsSetupGuidReconciler.reconcile(
                            HIGHER_GUID.toUpperCase(),
                            false,
                            setup(
                                    LOWER_GUID,
                                    null));
            assertEquals(
                    IdsSetupGuidReconciler.Action
                            .COMPLETE_SIMULTANEOUS_REMOTE_WINS,
                    upper.action);
        }

    private static IdsControlChannelCodec.SetupChannelMessage
                setup(
                        String remoteGuid,
                        String forLocalGuid) {
            return new IdsControlChannelCodec.SetupChannelMessage(
                    IdsControlChannelCodec.TYPE_SETUP_CHANNEL,
                    IdsControlChannelCodec.PROTOCOL_TCP,
                    49152,
                    IdsControlChannelCodec.DATA_PORT,
                    remoteGuid,
                    forLocalGuid,
                    IdsServiceConnectorName.LOCAL_ACCOUNT,
                    IdsServiceConnectorName.LOCAL_DELIVERY_SERVICE,
                    IdsUtunConnectionName.defaultPaired(
                            IdsUtunConnectionName.PRIORITY_DEFAULT,
                            IdsUtunConnectionName.PROTECTION_CLASS_C),
                    null);
        }

    private static IdsControlChannelCodec
                .SetupEncryptedChannelMessage encryptedSetup(
                        String remoteGuid,
                        String forLocalGuid) {
            return new IdsControlChannelCodec
                    .SetupEncryptedChannelMessage(
                            IdsControlChannelCodec.PROTOCOL_TCP,
                            49152,
                            IdsControlChannelCodec.DATA_PORT,
                            remoteGuid,
                            forLocalGuid,
                            IdsServiceConnectorName.LOCAL_ACCOUNT,
                            IdsServiceConnectorName
                                    .LOCAL_DELIVERY_SERVICE,
                            IdsUtunConnectionName.defaultPaired(
                                    IdsUtunConnectionName
                                            .PRIORITY_DEFAULT,
                                    IdsUtunConnectionName
                                            .PROTECTION_CLASS_C),
                            1,
                            2,
                            new byte[60]);
        }

    // --- IdsStaleFlowStoreTest ---

    @Test
        public void transportAndAddressClassesRemainIndependentForTheSamePairedEndpoints() {
            byte[] localD = new byte[16], remoteD = new byte[16];
            localD[9] = remoteD[9] = AppleNetworkRelayInnerAddresses.CLASS_D_MARKER;
            localD[15] = 1; remoteD[15] = 2;
            byte[] localC = localD.clone(), remoteC = remoteD.clone();
            localC[9] = remoteC[9] = AppleNetworkRelayInnerAddresses.CLASS_C_MARKER;
            var record = new IdsStaleFlowRecord(OrdinaryIkeAuth.DataClass.CLASS_C,
                    localD, remoteD, 61315, 49155, 10, -1, 1);
            assertTrue(record.matchesAddresses(localD, remoteD, localC, remoteC));
            var otherClass = new IdsStaleFlowRecord(OrdinaryIkeAuth.DataClass.CLASS_D,
                    localC, remoteC, 61315, 49156, 10, -1, 1);
            assertTrue(otherClass.matchesAddresses(localD, remoteD, localC, remoteC));
            org.junit.Assert.assertFalse(record.matchesAddresses(remoteD, localD, remoteC, localC));
            byte[] otherWatch = remoteD.clone(); otherWatch[14] = 1;
            org.junit.Assert.assertFalse(record.matchesAddresses(localD, otherWatch, localC, remoteC));
        }

    @Test
        public void staleFlowsMustMatchBothAddressesOfOneAuthenticatedPair() {
            byte[] localD = new byte[16], remoteD = new byte[16];
            byte[] localC = new byte[16], remoteC = new byte[16];
            localD[15] = 1; remoteD[15] = 2; localC[15] = 3; remoteC[15] = 4;
            IdsStaleFlowRecord record = new IdsStaleFlowRecord(
                    OrdinaryIkeAuth.DataClass.CLASS_C, localC, remoteC,
                    61314, 49154, 10, -1, 1);
            assertTrue(record.matchesAddresses(localD, remoteD, localC, remoteC));
            assertTrue(record.matchesAddresses(localC, remoteC, localD, remoteD));
            byte[] otherWatch = remoteC.clone(); otherWatch[14] = 1;
            org.junit.Assert.assertFalse(record.matchesAddresses(localD, remoteD, localC, otherWatch));
            org.junit.Assert.assertFalse(record.matchesAddresses(localD, remoteD, null, null));
        }

    @Test
        public void storeRoundTripsRecordsAndSkipsMalformedLines() throws Exception {
            File temp = Files.createTempFile("stale-flows", ".v1").toFile();
            temp.deleteOnExit();
            File previous = IdsStaleFlowStore.storeFile;
            IdsStaleFlowStore.storeFile = temp;
            try {
                byte[] local = new byte[16];
                byte[] remote = new byte[16];
                for (int i = 0; i < 16; i++) {
                    local[i] = (byte) (0xa0 + i);
                    remote[i] = (byte) (0x50 + i);
                }
                IdsStaleFlowRecord record =
                        new IdsStaleFlowRecord(
                                OrdinaryIkeAuth.DataClass.CLASS_D,
                                local,
                                remote,
                                61315,
                                49173,
                                3095449250L,
                                2129125759L,
                                1759656000000L);
                IdsStaleFlowStore.save(List.of(record));
                // A torn tail line must not lose the valid records.
                java.nio.file.Files.write(
                        temp.toPath(),
                        (record.encode() + "\ngarbage line without fields\n")
                                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                List<IdsStaleFlowRecord> loaded = IdsStaleFlowStore.load();
                assertEquals(1, loaded.size());
                IdsStaleFlowRecord restored = loaded.get(0);
                assertEquals(OrdinaryIkeAuth.DataClass.CLASS_D, restored.dataClass);
                assertEquals(61315, restored.localPort);
                assertEquals(49173, restored.remotePort);
                assertEquals(3095449250L, restored.peerAck);
                assertEquals(2129125759L, restored.peerTimestamp);
                assertEquals(1759656000000L, restored.lastSeenEpochMs);
                org.junit.Assert.assertArrayEquals(local, restored.localAddress);
                org.junit.Assert.assertArrayEquals(remote, restored.remoteAddress);

                // Merge with a fresher observation of the same tuple wins.
                IdsStaleFlowRecord fresher =
                        new IdsStaleFlowRecord(
                                OrdinaryIkeAuth.DataClass.CLASS_D,
                                local,
                                remote,
                                61315,
                                49173,
                                3095449260L,
                                -1L,
                                1759656100000L);
                IdsStaleFlowStore.merge(List.of(fresher));
                List<IdsStaleFlowRecord> merged = IdsStaleFlowStore.load();
                assertEquals(1, merged.size());
                assertEquals(3095449260L, merged.get(0).peerAck);
                assertTrue(IdsStaleFlowStore.load().get(0).lastSeenEpochMs
                        == 1759656100000L);
            } finally {
                IdsStaleFlowStore.storeFile = previous;
            }
        }
}
