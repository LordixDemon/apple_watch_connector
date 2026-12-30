package dev.applewatchandroid.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class LegacyS3PostConnectTest {
    @Test
    public void legacyS3PipeSkipsProxyButEmitsLinkDirectorAnnouncements() {
        checkPostConnect(null, false);
        checkPostConnect("19U512", false);
    }

    @Test
    public void watchOs10StrategyThreeAnnouncesTheInternetRelay() {
        checkPostConnect("20R361", true);
        checkPostConnect("21S71", true);
        checkPostConnect("21S651a", true);
    }

    @Test
    public void malformedOrLegacyBuildsKeepRelayDisabledAndStandbyAndLateUpgradeWork() {
        for (String badBuild : new String[]{
                null, "watchOS 6-11", "19U512", "20A", "20Afoo", "20A1234567", "3.2.3"}) {
            checkPostConnect(badBuild, false);
        }

        // Verify allowLegacyS3InternetRelay("21S71") without enableInternetRelay(...) yields
        // enabled() == false && legacyS3() == false (maps to Standby), and late-upgrade works.
        SecureRandom random = new SecureRandom();
        byte[] localUuid = new byte[16];
        Arrays.fill(localUuid, (byte) 0xAA);
        localUuid[0] = (byte) 0xFF;
        byte[] localPrelude = NrLinkBluetoothPrelude.encode(
                NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS,
                localUuid, NrLinkBluetoothPrelude.FLAG_COMPANION_APL);
        byte[] remoteUuid = new byte[16];
        Arrays.fill(remoteUuid, (byte) 0x55);
        remoteUuid[0] = 0x11;
        byte[] remotePrelude = NrLinkBluetoothPrelude.encodeUuidOnly(
                NrLinkBluetoothPrelude.PairingState.fromWireValue(10), remoteUuid);

        AppleNetworkRelayPairingMaterial watchMaterial = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = null;
        byte[] classC64 = null;
        OrdinaryIkeAuth.PeerMaterial peer = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        AppleNetworkRelayInnerAddresses classDAddresses = null;
        AppleNetworkRelayInnerAddresses classCAddresses = null;
        AppleNetworkRelayInnerAddresses pipeAddresses = null;
        OrdinaryIkeAuth.ResponderProfile profileD = null;
        OrdinaryIkeAuth.ResponderProfile profileC = null;
        AppleNetworkRelayPairingMaterial localD = null;
        AppleNetworkRelayPairingMaterial localC = null;
        OrdinaryClassDSession classD = null;
        OrdinaryClassDSession classC = null;
        IkeV2SessionCrypto.IkeSaKeys classDKeys = null;
        IkeV2SessionCrypto.IkeSaKeys classCKeys = null;
        LegacyS3PipeSession legacyS3 = null;
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator ids = null;
        NormalLinkIdsSessionBridge bridge = null;
        try {
            classD64 = watchMaterial.classDPublicKeysLegacyPayload();
            classC64 = watchMaterial.classCPublicKeysLegacyPayload();
            peer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(null, classD64, classC64);
            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            classDAddresses = copyAddresses(addresses);
            classCAddresses = copyAddresses(addresses);
            pipeAddresses = copyAddresses(addresses);
            profileD = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, "iPhone", "23G71",
                    UUID.randomUUID().toString(), 13, true, true);
            profileC = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, "iPhone", "23G71",
                    UUID.randomUUID().toString(), 13, true, true);
            localD = AppleNetworkRelayPairingMaterial.generate(random);
            localC = AppleNetworkRelayPairingMaterial.generate(random);

            classD = OrdinaryClassDSession.createPendingLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_D,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    localD,
                    peer.copy(),
                    localPrelude,
                    remotePrelude,
                    profileD,
                    classDAddresses);
            localD = null;
            classDAddresses = null;
            profileD = null;
            classC = OrdinaryClassDSession.createPendingLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_C,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    localC,
                    peer.copy(),
                    localPrelude,
                    remotePrelude,
                    profileC,
                    classCAddresses);
            localC = null;
            classCAddresses = null;
            profileC = null;
            classDKeys = newIkeKeys(random);
            classD.replaceLegacyS3Sa(
                    classDKeys,
                    new byte[]{0x01, 0x02, 0x03, 0x04},
                    new byte[]{0x05, 0x06, 0x07, 0x08});
            classDKeys = null;
            classCKeys = newIkeKeys(random);
            classC.replaceLegacyS3Sa(
                    classCKeys,
                    new byte[]{0x11, 0x12, 0x13, 0x14},
                    new byte[]{0x15, 0x16, 0x17, 0x18});
            classCKeys = null;
            legacyS3 = new LegacyS3PipeSession(
                    random, localPrelude, remotePrelude,
                    "iPhone", "23G71", UUID.randomUUID().toString());
            pipe = NormalLinkPipeSession.resumePreEstablishedLegacyS3(
                    new L2capErtmSession(0x0041, 0x0041, true),
                    localPrelude,
                    remotePrelude,
                    pipeAddresses,
                    classD,
                    classC,
                    legacyS3);
            classD = null;
            classC = null;
            legacyS3 = null;
            pipeAddresses = null;

            ids = new IdsModernSessionCoordinator(
                    new SecureRandom(),
                    100L,
                    pipe.localClassD(),
                    pipe.remoteClassD(),
                    pipe.localClassC(),
                    pipe.remoteClassC(),
                    "00000000-0000-4000-8000-000000000001",
                    true);
            bridge = new NormalLinkIdsSessionBridge(pipe, ids);
            ids = null;

            // Step 1: Early enableInternetRelay before build known -> disabled, legacyS3=true.
            List<String> logs = new ArrayList<>();
            bridge.enableInternetRelay(logs::add);
            assertEquals(1, logs.size());
            assertTrue(logs.get(0).startsWith("INTERNET RELAY DISABLED"));
            assertTrue(!bridge.internetRelayTelemetry().enabled());
            assertTrue(bridge.internetRelayTelemetry().legacyS3());

            // Step 2: Allow watchOS 10 build WITHOUT calling enableInternetRelay -> Standby
            // (enabled == false && legacyS3 == false).
            bridge.allowLegacyS3InternetRelay("21S71");
            WatchInternetRelaySession.TelemetrySnapshot standby = bridge.internetRelayTelemetry();
            assertTrue("Standby telemetry must have enabled=false", !standby.enabled());
            assertTrue("Standby telemetry must have legacyS3=false", !standby.legacyS3());

            // Step 3: Late upgrade enableInternetRelay -> enabled=true and emits 0xC60D announcement!
            logs.clear();
            bridge.enableInternetRelay(logs::add);
            WatchInternetRelaySession.TelemetrySnapshot active = bridge.internetRelayTelemetry();
            assertTrue("Late-upgraded relay must be enabled", active.enabled());
            assertTrue("Late-upgraded relay must report legacyS3=false", !active.legacyS3());
            for (byte[] frame : bridge.pollLinkDirectorAnnouncements(10_000L)) {
                Arrays.fill(frame, (byte) 0);
            }
            assertTrue("Late-upgraded relay must emit authenticated 0xC60D proxy notification",
                    logs.stream().anyMatch(line -> line.startsWith("PROXY NOTIFY TX: authenticated 0xC60D")));
        } finally {
            if (bridge != null) {
                bridge.close();
            } else if (pipe != null) {
                pipe.close();
            } else {
                if (classD != null) classD.close();
                if (classC != null) classC.close();
                if (legacyS3 != null) legacyS3.close();
            }
            if (ids != null) ids.close();
            if (addresses != null) addresses.destroy();
            if (classDAddresses != null) classDAddresses.destroy();
            if (classCAddresses != null) classCAddresses.destroy();
            if (pipeAddresses != null) pipeAddresses.destroy();
            if (profileD != null) profileD.destroy();
            if (profileC != null) profileC.destroy();
            if (localD != null) localD.destroy();
            if (localC != null) localC.destroy();
            if (classDKeys != null) classDKeys.destroy();
            if (classCKeys != null) classCKeys.destroy();
            if (peer != null) peer.destroy();
            if (watchMaterial != null) watchMaterial.destroy();
            if (classD64 != null) Arrays.fill(classD64, (byte) 0);
            if (classC64 != null) Arrays.fill(classC64, (byte) 0);
        }
    }

    private static void checkPostConnect(String peerBuild, boolean relay) {
        SecureRandom random = new SecureRandom();
        byte[] localUuid = new byte[16];
        Arrays.fill(localUuid, (byte) 0xAA);
        localUuid[0] = (byte) 0xFF;
        byte[] localPrelude = NrLinkBluetoothPrelude.encode(
                NrLinkBluetoothPrelude.PairingState.PAIR_WITH_OOB_KEY_OR_IDS_KEYS,
                localUuid, NrLinkBluetoothPrelude.FLAG_COMPANION_APL);
        byte[] remoteUuid = new byte[16];
        Arrays.fill(remoteUuid, (byte) 0x55);
        remoteUuid[0] = 0x11;
        byte[] remotePrelude = NrLinkBluetoothPrelude.encodeUuidOnly(
                NrLinkBluetoothPrelude.PairingState.fromWireValue(10), remoteUuid);

        AppleNetworkRelayPairingMaterial watchMaterial = AppleNetworkRelayPairingMaterial.generate(random);
        byte[] classD64 = null;
        byte[] classC64 = null;
        OrdinaryIkeAuth.PeerMaterial peer = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        AppleNetworkRelayInnerAddresses classDAddresses = null;
        AppleNetworkRelayInnerAddresses classCAddresses = null;
        AppleNetworkRelayInnerAddresses pipeAddresses = null;
        OrdinaryIkeAuth.ResponderProfile profileD = null;
        OrdinaryIkeAuth.ResponderProfile profileC = null;
        AppleNetworkRelayPairingMaterial localD = null;
        AppleNetworkRelayPairingMaterial localC = null;
        OrdinaryClassDSession classD = null;
        OrdinaryClassDSession classC = null;
        IkeV2SessionCrypto.IkeSaKeys classDKeys = null;
        IkeV2SessionCrypto.IkeSaKeys classCKeys = null;
        LegacyS3PipeSession legacyS3 = null;
        NormalLinkPipeSession pipe = null;
        IdsModernSessionCoordinator ids = null;
        NormalLinkIdsSessionBridge bridge = null;
        try {
            classD64 = watchMaterial.classDPublicKeysLegacyPayload();
            classC64 = watchMaterial.classCPublicKeysLegacyPayload();
            peer = OrdinaryIkeAuth.PeerMaterial.fromLegacyPairingPayloads(null, classD64, classC64);
            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            classDAddresses = copyAddresses(addresses);
            classCAddresses = copyAddresses(addresses);
            pipeAddresses = copyAddresses(addresses);
            profileD = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, "iPhone", "23G71",
                    UUID.randomUUID().toString(), 13, true, true);
            profileC = OrdinaryIkeAuth.ResponderProfile.createLegacyS3(
                    addresses, localPrelude, "iPhone", "23G71",
                    UUID.randomUUID().toString(), 13, true, true);
            localD = AppleNetworkRelayPairingMaterial.generate(random);
            localC = AppleNetworkRelayPairingMaterial.generate(random);

            classD = OrdinaryClassDSession.createPendingLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_D,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    localD,
                    peer.copy(),
                    localPrelude,
                    remotePrelude,
                    profileD,
                    classDAddresses);
            localD = null;
            classDAddresses = null;
            profileD = null;
            classC = OrdinaryClassDSession.createPendingLegacyS3(
                    OrdinaryIkeAuth.DataClass.CLASS_C,
                    random,
                    NrLinkBluetoothPrelude.LocalRole.RESPONDER,
                    localC,
                    peer.copy(),
                    localPrelude,
                    remotePrelude,
                    profileC,
                    classCAddresses);
            localC = null;
            classCAddresses = null;
            profileC = null;
            classDKeys = newIkeKeys(random);
            classD.replaceLegacyS3Sa(
                    classDKeys,
                    new byte[]{0x01, 0x02, 0x03, 0x04},
                    new byte[]{0x05, 0x06, 0x07, 0x08});
            classDKeys = null;
            classCKeys = newIkeKeys(random);
            classC.replaceLegacyS3Sa(
                    classCKeys,
                    new byte[]{0x11, 0x12, 0x13, 0x14},
                    new byte[]{0x15, 0x16, 0x17, 0x18});
            classCKeys = null;
            legacyS3 = new LegacyS3PipeSession(
                    random, localPrelude, remotePrelude,
                    "iPhone", "23G71", UUID.randomUUID().toString());
            pipe = NormalLinkPipeSession.resumePreEstablishedLegacyS3(
                    new L2capErtmSession(0x0041, 0x0041, true),
                    localPrelude,
                    remotePrelude,
                    pipeAddresses,
                    classD,
                    classC,
                    legacyS3);
            classD = null;
            classC = null;
            legacyS3 = null;
            pipeAddresses = null;

            assertTrue(pipe.isLegacyS3());
            List<String> logs = new ArrayList<>();
            pipe.enableLinkDirectorAnnouncements(1_000L, logs::add);
            byte[] localDAddress = pipe.localClassD();
            try {
                pipe.enableProxyAnnouncement(localDAddress, ShoesProxyCodec.PROXY_PORT, logs::add);
            } finally {
                Arrays.fill(localDAddress, (byte) 0);
            }
            List<byte[]> directorFrames = pipe.pollLinkDirectorAnnouncements(0L);
            assertTrue("legacy S3 must emit LinkDirector announcements",
                    !directorFrames.isEmpty());
            assertTrue(logs.stream().anyMatch(line -> line.startsWith("LINK DIRECTOR TX:")));
            assertTrue(logs.stream().noneMatch(line -> line.contains("PROXY NOTIFY")));
            for (byte[] frame : directorFrames) {
                Arrays.fill(frame, (byte) 0);
            }
            logs.clear();

            ids = new IdsModernSessionCoordinator(
                    new SecureRandom(),
                    100L,
                    pipe.localClassD(),
                    pipe.remoteClassD(),
                    pipe.localClassC(),
                    pipe.remoteClassC(),
                    "00000000-0000-4000-8000-000000000001",
                    true);
            bridge = new NormalLinkIdsSessionBridge(pipe, ids);
            ids = null;
            assertTrue(bridge.isLegacyS3());
            bridge.allowLegacyS3InternetRelay(peerBuild);
            bridge.enableInternetRelay(logs::add);
            assertEquals(!relay, bridge.internetRelayTelemetry().legacyS3());
            if (relay) {
                assertTrue(logs.stream().noneMatch(line -> line.startsWith("INTERNET RELAY DISABLED")));
                for (byte[] frame : bridge.pollLinkDirectorAnnouncements(10_000L)) {
                    Arrays.fill(frame, (byte) 0);
                }
                assertTrue("the Watch must actually be told about the relay",
                        logs.stream().anyMatch(line -> line.startsWith("PROXY NOTIFY TX: authenticated 0xC60D")));
            } else {
                assertEquals(1, logs.size());
                assertTrue(logs.get(0).startsWith("INTERNET RELAY DISABLED"));
            }
        } finally {
            if (bridge != null) {
                bridge.close();
            } else if (pipe != null) {
                pipe.close();
            } else {
                if (classD != null) {
                    classD.close();
                }
                if (classC != null) {
                    classC.close();
                }
                if (legacyS3 != null) {
                    legacyS3.close();
                }
            }
            if (ids != null) {
                ids.close();
            }
            if (addresses != null) {
                addresses.destroy();
            }
            if (classDAddresses != null) {
                classDAddresses.destroy();
            }
            if (classCAddresses != null) {
                classCAddresses.destroy();
            }
            if (pipeAddresses != null) {
                pipeAddresses.destroy();
            }
            if (profileD != null) {
                profileD.destroy();
            }
            if (profileC != null) {
                profileC.destroy();
            }
            if (localD != null) {
                localD.destroy();
            }
            if (localC != null) {
                localC.destroy();
            }
            if (classDKeys != null) {
                classDKeys.destroy();
            }
            if (classCKeys != null) {
                classCKeys.destroy();
            }
            if (peer != null) {
                peer.destroy();
            }
            if (watchMaterial != null) {
                watchMaterial.destroy();
            }
            if (classD64 != null) {
                Arrays.fill(classD64, (byte) 0);
            }
            if (classC64 != null) {
                Arrays.fill(classC64, (byte) 0);
            }
        }
    }

    @Test
    public void linkLocalValidationRejectsZeroIidAndSelf() {
        byte[] host = new byte[16];
        host[0] = (byte) 0xfe;
        host[1] = (byte) 0x80;
        host[15] = 0x01;
        byte[] validWatch = new byte[16];
        validWatch[0] = (byte) 0xfe;
        validWatch[1] = (byte) 0x80;
        validWatch[15] = 0x02;
        byte[] zeroIid = new byte[16];
        zeroIid[0] = (byte) 0xfe;
        zeroIid[1] = (byte) 0x80;
        byte[] global = new byte[16];
        global[0] = (byte) 0x20;
        assertTrue(NormalLinkIdsSessionBridge.isUsableWatchLinkLocal(validWatch, host));
        assertTrue(!NormalLinkIdsSessionBridge.isUsableWatchLinkLocal(zeroIid, host));
        assertTrue(!NormalLinkIdsSessionBridge.isUsableWatchLinkLocal(host, host));
        assertTrue(!NormalLinkIdsSessionBridge.isUsableWatchLinkLocal(global, host));
    }

    private static AppleNetworkRelayInnerAddresses copyAddresses(
            AppleNetworkRelayInnerAddresses source) {
        byte[] initiatorD = source.initiatorClassD();
        byte[] responderD = source.responderClassD();
        byte[] initiatorC = source.initiatorClassC();
        byte[] responderC = source.responderClassC();
        try {
            return AppleNetworkRelayInnerAddresses.fromAuthoritative(
                    initiatorD, responderD, initiatorC, responderC);
        } finally {
            Arrays.fill(initiatorD, (byte) 0);
            Arrays.fill(responderD, (byte) 0);
            Arrays.fill(initiatorC, (byte) 0);
            Arrays.fill(responderC, (byte) 0);
        }
    }

    private static IkeV2SessionCrypto.IkeSaKeys newIkeKeys(SecureRandom random) {
        byte[] skD = new byte[64];
        byte[] skEi = new byte[36];
        byte[] skEr = new byte[36];
        byte[] skPi = new byte[64];
        byte[] skPr = new byte[64];
        byte[] initiatorSpi = new byte[8];
        byte[] responderSpi = new byte[8];
        byte[] initiatorNonce = new byte[32];
        byte[] responderNonce = new byte[32];
        random.nextBytes(skD);
        random.nextBytes(skEi);
        random.nextBytes(skEr);
        random.nextBytes(skPi);
        random.nextBytes(skPr);
        random.nextBytes(initiatorSpi);
        random.nextBytes(responderSpi);
        random.nextBytes(initiatorNonce);
        random.nextBytes(responderNonce);
        return new IkeV2SessionCrypto.IkeSaKeys(
                skD, skEi, skEr, skPi, skPr,
                initiatorSpi, responderSpi,
                initiatorNonce, responderNonce);
    }
}
