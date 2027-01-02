package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.BridgeTestBytes.hex;
import static dev.applewatchandroid.bridge.IdsModernTestRig.phone;
import static dev.applewatchandroid.bridge.IdsModernTestRig.pump;
import static dev.applewatchandroid.bridge.IdsModernTestRig.watch;
import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Core regression tests for Issues #68 (Watch8,3 watchOS 27 FE25 &amp; RSSI=127 hardening),
 * #67 (Apple Root CA scoped HTTPS trust &amp; SUBError 3 diagnostics/escaping), and
 * #64 ("local" iTunesStore placeholder filtering, OTA checkpoint lifecycle, and post-OTA IDS
 * control adaptation / Class-D fallback).
 */
public final class Issues646768CoreRegressionTest {
    private static final UUID PAIR = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID EPOCH = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
    private static final long NOW = 1_770_000_000_000L;

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // =========================================================================
    // Workstream 1 (#68): Watch8,3 watchOS 27 FE25 & built-in HAL rssi=127
    // =========================================================================

    @Test
    public void watch83WatchOs27NonCanonicalTrailingFlagsAcceptedByMetadataHciAndSetupCoordinator() {
        byte[] idBytes = WatchSetupMetadataCodec.encodeIdentifier(4, 26943, 19, 14);
        // Live Watch8,3 (watchOS 27.3.1, 0x001B0301) extended metadata with bit 53 set (0x0C)
        byte[] metaBytes = hex("6C 40 30 00 D8 18 0C");

        WatchSetupMetadataCodec.Identifier id = WatchSetupMetadataCodec.decodeIdentifier(idBytes);
        WatchSetupMetadataCodec.ExtendedMetadata meta = WatchSetupMetadataCodec.decodeExtendedMetadata(metaBytes);
        assertEquals(27, meta.pairingVersion);
        assertEquals("Watch8,3", meta.productType());
        assertEquals("27.3.1", meta.systemVersionString());
        assertFalse("Byte 6 trailing bit 0x04 must still be observable via hasCanonicalPadding",
                meta.hasCanonicalPadding);
        assertEquals(4, meta.trailingFlags());
        assertTrue(WatchSetupMetadataCodec.isNetworkRelayAdvertisement(id, meta));
        assertTrue(WatchSetupMetadataCodec.isNetworkRelayCandidate(id, meta, 26, 27));

        byte[] adData = buildFe25SetupAd(idBytes, metaBytes);
        HciCodec.WatchSetupPayload parsed = HciCodec.parseWatchSetupPayload(adData);
        assertNotNull(parsed);
        assertEquals(12, parsed.watchSetupData.length);
        assertEquals((byte) 0x0C, parsed.watchSetupData[11]);

        byte[] addr = new byte[]{0x11, 0x22, 0x33, 0x44, 0x55, (byte) 0xC1};
        HciCodec.AdvertisingReport valid = new HciCodec.AdvertisingReport(0, 1, addr, -58, adData, parsed);
        assertTrue(valid.isExpectedTarget());

        // RSSI bounds checks (-127..+20 valid; >= -90 target)
        assertFalse(HciCodec.isValidRssi(-128));
        assertTrue(HciCodec.isValidRssi(-127));
        assertTrue(HciCodec.isValidRssi(-90));
        assertTrue(HciCodec.isValidRssi(0));
        assertTrue(HciCodec.isValidRssi(20));
        assertFalse(HciCodec.isValidRssi(21));
        assertFalse(HciCodec.isValidRssi(127));

        assertTrue(new HciCodec.AdvertisingReport(0, 1, addr, -90, adData, parsed).isExpectedTarget());
        assertTrue(new HciCodec.AdvertisingReport(0, 1, addr, 20, adData, parsed).isExpectedTarget());
        assertFalse(new HciCodec.AdvertisingReport(0, 1, addr, -91, adData, parsed).isExpectedTarget());
        assertFalse(new HciCodec.AdvertisingReport(0, 1, addr, 21, adData, parsed).isExpectedTarget());
        assertFalse(new HciCodec.AdvertisingReport(0, 1, addr, 127, adData, parsed).isExpectedTarget());

        // Verify AppleWatchSetupCoordinator accepts Watch8,3 advertisement with IOS_27_0_1 profile.
        AppleWatchSetupCoordinator coordinator = new AppleWatchSetupCoordinator();
        coordinator.useProfile(CompanionProtocolProfile.forPeerMaximum(meta.pairingVersion));
        var start = coordinator.beginGeneration(1L, id, meta);
        assertEquals(AppleWatchSetupCoordinator.Phase.CANDIDATE_READY, coordinator.snapshot().phase);
        assertFalse(start.isEmpty());
    }

    @Test
    public void watchSetupTargetSelectorInheritsValidRssiAndNeverLeaksInvalidRssi() {
        byte[] idBytes = WatchSetupMetadataCodec.encodeIdentifier(4, 12345, 19, 14);
        byte[] metaBytes = hex("6C 40 30 00 D8 18 0C");
        byte[] setupAd = buildFe25SetupAd(idBytes, metaBytes);
        HciCodec.WatchSetupPayload setup = HciCodec.parseWatchSetupPayload(setupAd);
        byte[] addrA = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, (byte) 0xC1};
        byte[] addrB = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, (byte) 0xC2};
        byte[] addrC = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, (byte) 0xC3};
        byte[] addrD = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, (byte) 0xC4};
        byte[] addrE = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, (byte) 0xC5};

        WatchSetupTargetSelector selector = new WatchSetupTargetSelector();

        // 1. Valid ADV_IND (-55) then SCAN_RSP with FE25 setup & rssi=127 -> inherits -55
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrA, -55, new byte[0], null), 100L));
        HciCodec.AdvertisingReport fromScanRsp = selector.accept(
                new HciCodec.AdvertisingReport(4, 1, addrA, 127, setupAd, setup), 200L);
        assertNotNull(fromScanRsp);
        assertEquals(-55, fromScanRsp.rssi);
        assertEquals(0, fromScanRsp.eventType);
        assertFalse(fromScanRsp.extendedReport);

        // 2. Valid ADV_IND (-62) then extended ADV_IND (0x13, extendedReport=true) with rssi=127 -> preserves eventType & extendedReport
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0x13, 1, addrB, -62, new byte[0], null, true), 300L));
        HciCodec.AdvertisingReport fromExtAdv = selector.accept(
                new HciCodec.AdvertisingReport(0x13, 1, addrB, 127, setupAd, setup, true), 400L);
        assertNotNull(fromExtAdv);
        assertEquals(-62, fromExtAdv.rssi);
        assertEquals(0x13, fromExtAdv.eventType);
        assertTrue(fromExtAdv.extendedReport);

        // 3. Invalid ADV_IND (127) then invalid SCAN_RSP (127) -> rejected (never leaks 127)
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrC, 127, new byte[0], null), 500L));
        assertNull(selector.accept(new HciCodec.AdvertisingReport(4, 1, addrC, 127, setupAd, setup), 600L));

        // 4. Too-weak ADV_IND (-95) then invalid SCAN_RSP (127) -> inherits -95 -> rejected (< -90)
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrD, -95, new byte[0], null), 700L));
        assertNull(selector.accept(new HciCodec.AdvertisingReport(4, 1, addrD, 127, setupAd, setup), 800L));

        // 5. Invalid ADV_IND (127) then valid SCAN_RSP (-50) -> accepted with -50
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrE, 127, new byte[0], null), 900L));
        HciCodec.AdvertisingReport validScanRsp = selector.accept(
                new HciCodec.AdvertisingReport(4, 1, addrE, -50, setupAd, setup), 1000L);
        assertNotNull(validScanRsp);
        assertEquals(-50, validScanRsp.rssi);
    }

    @Test
    public void legacyTargetSelectorInheritsValidRssiOnBothAdvIndAndScanRspAndNeverLeaks127() {
        byte[] nameS2 = completeNameAd("22222CAA");
        byte[] addrA = new byte[]{0x20, 0x21, 0x22, 0x23, 0x24, (byte) 0xC1};
        byte[] addrB = new byte[]{0x20, 0x21, 0x22, 0x23, 0x24, (byte) 0xC2};
        byte[] addrC = new byte[]{0x20, 0x21, 0x22, 0x23, 0x24, (byte) 0xC3};

        LegacyWatchPairingCodec.LegacyTargetSelector selector =
                new LegacyWatchPairingCodec.LegacyTargetSelector();

        // Unbacked rssi=127 or out-of-range rssi=25 rejected
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrC, 127, nameS2, null), 100L));
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrC, 25, nameS2, null), 110L));

        // Valid connectable ADV_IND (-58) then follow-up ADV_IND with S2 name & rssi=127 -> inherits -58
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrA, -58, new byte[0], null), 200L));
        HciCodec.AdvertisingReport matchedAdv = selector.accept(
                new HciCodec.AdvertisingReport(0, 1, addrA, 127, nameS2, null), 300L);
        assertNotNull(matchedAdv);
        assertEquals(-58, matchedAdv.rssi);

        // Valid connectable ADV_IND (-64) then SCAN_RSP with S2 name & rssi=127 -> inherits -64 (never overwrites with 127)
        assertNull(selector.accept(new HciCodec.AdvertisingReport(0, 1, addrB, -64, new byte[0], null), 400L));
        HciCodec.AdvertisingReport matchedScanRsp = selector.accept(
                new HciCodec.AdvertisingReport(4, 1, addrB, 127, nameS2, null), 500L);
        assertNotNull(matchedScanRsp);
        assertEquals(-64, matchedScanRsp.rssi);
    }

    @Test
    public void ordinaryClassDAndClassCSessionsAcceptFutureBilateralRemoteFlagsAndRejectTlsOrLocalFlags() {
        SecureRandom random = new SecureRandom();
        byte[] localUuid = new byte[NrLinkBluetoothPrelude.UUID_LENGTH];
        byte[] remoteUuid = new byte[NrLinkBluetoothPrelude.UUID_LENGTH];
        remoteUuid[15] = 1;
        int watch27FutureFlags = NrLinkBluetoothPrelude.FLAG_COMPANION_APL
                | NrLinkBluetoothPrelude.FLAG_MULTIPLEXED_AS_FOR_NWSC
                | (1 << 3);
        int tlsWithFutureFlags = NrLinkBluetoothPrelude.FLAG_USES_TLS | (1 << 3);

        byte[] localPrelude = null;
        byte[] localNonZeroFlagsPrelude = null;
        byte[] remoteFutureFlagsPrelude = null;
        byte[] remoteTlsFlagsPrelude = null;
        AppleNetworkRelayInnerAddresses addresses = null;
        AppleNetworkRelayPairingMaterial remoteMaterial = null;
        AppleNetworkRelayPairingMaterial classDLocal = null;
        AppleNetworkRelayPairingMaterial classCLocal = null;
        AppleNetworkRelayPairingMaterial rejectLocal = null;
        OrdinaryIkeAuth.PeerMaterial classDPeer = null;
        OrdinaryIkeAuth.PeerMaterial classCPeer = null;
        OrdinaryIkeAuth.PeerMaterial rejectPeer = null;
        OrdinaryIkeAuth.ResponderProfile classDProfile = null;
        OrdinaryIkeAuth.ResponderProfile classCProfile = null;
        OrdinaryIkeAuth.ResponderProfile rejectProfile = null;
        OrdinaryIkeAuth.ResponderProfile nonZeroLocalProfile = null;
        OrdinaryClassDSession classD = null;
        OrdinaryClassDSession classC = null;
        try {
            localPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                    localUuid,
                    0);
            localNonZeroFlagsPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                    localUuid,
                    1 << 3);
            remoteFutureFlagsPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                    remoteUuid,
                    watch27FutureFlags);
            remoteTlsFlagsPrelude = NrLinkBluetoothPrelude.encode(
                    NrLinkBluetoothPrelude.PairingState.MODERN_PAIRING_KEY_CONFIRMATION,
                    remoteUuid,
                    tlsWithFutureFlags);

            addresses = AppleNetworkRelayInnerAddresses.generate(random);
            remoteMaterial = AppleNetworkRelayPairingMaterial.generate(random);
            classDLocal = AppleNetworkRelayPairingMaterial.generate(random);
            classCLocal = AppleNetworkRelayPairingMaterial.generate(random);
            rejectLocal = AppleNetworkRelayPairingMaterial.generate(random);
            classDPeer = peerMaterialFrom(remoteMaterial);
            classCPeer = peerMaterialFrom(remoteMaterial);
            rejectPeer = peerMaterialFrom(remoteMaterial);
            classDProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "OnePlus 13", "CPH2655", null, 1, true, true);
            classCProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "OnePlus 13", "CPH2655", null, 1, true, true);
            rejectProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localPrelude, "OnePlus 13", "CPH2655", null, 1, true, true);
            nonZeroLocalProfile = new OrdinaryIkeAuth.ResponderProfile(
                    addresses, localNonZeroFlagsPrelude, "OnePlus 13", "CPH2655", null, 1, true, true);

            classD = OrdinaryClassDSession.create(
                    random,
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classDLocal,
                    classDPeer,
                    localPrelude,
                    remoteFutureFlagsPrelude,
                    classDProfile);
            assertEquals(OrdinaryClassDSession.Phase.INITIATOR_READY, classD.phase());

            classC = OrdinaryClassDSession.createClassC(
                    random,
                    NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                    classCLocal,
                    classCPeer,
                    localPrelude,
                    remoteFutureFlagsPrelude,
                    classCProfile);
            assertEquals(OrdinaryClassDSession.Phase.INITIATOR_READY, classC.phase());

            final byte[] fLocalPrelude = localPrelude;
            final byte[] fLocalNonZeroFlagsPrelude = localNonZeroFlagsPrelude;
            final byte[] fRemoteFutureFlagsPrelude = remoteFutureFlagsPrelude;
            final byte[] fRemoteTlsFlagsPrelude = remoteTlsFlagsPrelude;
            final AppleNetworkRelayPairingMaterial fRejectLocal = rejectLocal;
            final OrdinaryIkeAuth.PeerMaterial fRejectPeer = rejectPeer;
            final OrdinaryIkeAuth.ResponderProfile fRejectProfile = rejectProfile;
            final OrdinaryIkeAuth.ResponderProfile fNonZeroLocalProfile = nonZeroLocalProfile;

            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        try (OrdinaryClassDSession ignored = OrdinaryClassDSession.create(
                                random,
                                NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                                fRejectLocal,
                                fRejectPeer,
                                fLocalPrelude,
                                fRemoteTlsFlagsPrelude,
                                fRejectProfile)) {
                            // unreachable
                        }
                    });
            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        try (OrdinaryClassDSession ignored = OrdinaryClassDSession.createClassC(
                                random,
                                NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                                fRejectLocal,
                                fRejectPeer,
                                fLocalPrelude,
                                fRemoteTlsFlagsPrelude,
                                fRejectProfile)) {
                            // unreachable
                        }
                    });

            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        try (OrdinaryClassDSession ignored = OrdinaryClassDSession.create(
                                random,
                                NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                                fRejectLocal,
                                fRejectPeer,
                                fLocalNonZeroFlagsPrelude,
                                fRemoteFutureFlagsPrelude,
                                fNonZeroLocalProfile)) {
                            // unreachable
                        }
                    });
            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        try (OrdinaryClassDSession ignored = OrdinaryClassDSession.createClassC(
                                random,
                                NrLinkBluetoothPrelude.LocalRole.INITIATOR,
                                fRejectLocal,
                                fRejectPeer,
                                fLocalNonZeroFlagsPrelude,
                                fRemoteFutureFlagsPrelude,
                                fNonZeroLocalProfile)) {
                            // unreachable
                        }
                    });
        } finally {
            if (classD != null) {
                classD.close();
            }
            if (classC != null) {
                classC.close();
            }
            if (classDProfile != null) {
                classDProfile.destroy();
            }
            if (classCProfile != null) {
                classCProfile.destroy();
            }
            if (rejectProfile != null) {
                rejectProfile.destroy();
            }
            if (nonZeroLocalProfile != null) {
                nonZeroLocalProfile.destroy();
            }
            if (classDPeer != null) {
                classDPeer.destroy();
            }
            if (classCPeer != null) {
                classCPeer.destroy();
            }
            if (rejectPeer != null) {
                rejectPeer.destroy();
            }
            if (classDLocal != null) {
                classDLocal.destroy();
            }
            if (classCLocal != null) {
                classCLocal.destroy();
            }
            if (rejectLocal != null) {
                rejectLocal.destroy();
            }
            if (remoteMaterial != null) {
                remoteMaterial.destroy();
            }
            if (addresses != null) {
                addresses.destroy();
            }
            BridgeTestBytes.wipe(localUuid);
            BridgeTestBytes.wipe(remoteUuid);
            if (localPrelude != null) {
                BridgeTestBytes.wipe(localPrelude);
            }
            if (localNonZeroFlagsPrelude != null) {
                BridgeTestBytes.wipe(localNonZeroFlagsPrelude);
            }
            if (remoteFutureFlagsPrelude != null) {
                BridgeTestBytes.wipe(remoteFutureFlagsPrelude);
            }
            if (remoteTlsFlagsPrelude != null) {
                BridgeTestBytes.wipe(remoteTlsFlagsPrelude);
            }
        }
    }

    // =========================================================================
    // Workstream 2 (#67): Host-scoped AppleRootCaTrust & SUBError 3 diagnostics
    // =========================================================================

    @Test
    public void nsurlSessionProxySelectsAppleTrustOnlyForProductionHttpsAppleHosts() {
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("apple.com"));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("gdmf.apple.com"));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("GDMF.APPLE.COM."));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("cdn-apple.com"));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("updates.cdn-apple.com"));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("icloud.com"));
        assertTrue(NsurlSessionProxySession.isAppleTrustedHttpHost("p12-buy.icloud.com"));

        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost(null));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost(""));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("."));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost(".apple.com"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("gdmf.apple.com.."));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("gdmf..apple.com"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("evilapple.com"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("apple.com.evil.com"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("localhost"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("watch.local"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("17.253.144.10"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("[::1]"));
        assertFalse(NsurlSessionProxySession.isAppleTrustedHttpHost("gdmf.apple\u212A.com"));

        try (NsurlSessionProxySession prod = new NsurlSessionProxySession(msg -> {})) {
            OkHttpClient base = NsurlSessionProxySession.productionHttpClient();
            OkHttpClient appleTrust = NsurlSessionProxySession.appleTrustProductionHttpClient();
            assertNotSame(base, appleTrust);
            assertSame(appleTrust, prod.selectHttpClientFor(HttpUrl.get("https://gdmf.apple.com/v2/assets")));
            assertSame(appleTrust, prod.selectHttpClientFor(HttpUrl.get("https://updates.cdn-apple.com/ota.zip")));
            assertSame(appleTrust, prod.selectHttpClientFor(HttpUrl.get("https://setup.icloud.com/init")));
            assertSame(base, prod.selectHttpClientFor(HttpUrl.get("http://mesu.apple.com/assets")));
            assertSame(base, prod.selectHttpClientFor(HttpUrl.get("https://example.com/catalog")));
            assertSame(base, prod.selectHttpClientFor(null));
        }

        // Custom test-injected OkHttpClient must never be bypassed to production Apple-trust client.
        OkHttpClient custom = new OkHttpClient.Builder().build();
        try (NsurlSessionProxySession customSession = new NsurlSessionProxySession(
                custom, NsurlSessionProxySession.PRODUCTION_URL_POLICY, 5_000L, msg -> {})) {
            assertSame(custom, customSession.selectHttpClientFor(HttpUrl.get("https://gdmf.apple.com/v2/assets")));
        }
    }

    @Test
    public void nsurlSessionProxySslExceptionLogsDeepestRootCauseClassNameWithoutSecrets() throws Exception {
        List<String> logs = new CopyOnWriteArrayList<>();
        OkHttpClient failingClient = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    SSLHandshakeException ex = new SSLHandshakeException("secret-cert-CN=private.example");
                    ex.initCause(new CertificateException("middle-secret-token=1234",
                            new CertPathValidatorException("leaf-secret-url=https://user:pw@gdmf.apple.com/x?tok=9")));
                    throw ex;
                })
                .build();
        try (NsurlSessionProxySession proxy = new NsurlSessionProxySession(
                failingClient, uri -> {}, 5_000L, logs::add)) {
            // Drain initial StartedUp
            try (var started = proxy.pollOutbound()) {
                assertNotNull(started);
            }
            String watchLaunch = "11111111-2222-3333-4444-555555555555";
            String sessionUuid = "AAAAAAAA-1111-2222-3333-444444444444";
            byte[] configArchive = encodeSessionConfig("com.apple.mobileassetd.ota");
            NsurlSessionProxyCodec.SessionMessage sm1 = new NsurlSessionProxyCodec.SessionMessage(
                    "com.apple.mobileassetd.ota", sessionUuid, 1L, 200L, watchLaunch);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_CREATE_SESSION, false, null,
                    UUID.randomUUID().toString(),
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeCreateSession(new NsurlSessionProxyCodec.CreateSession(
                            sm1, configArchive, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE,
                            Boolean.FALSE, Boolean.FALSE, Boolean.FALSE)));

            byte[] reqArchive = NsurlSessionArchiveCodec.encodeRequest(
                    new NsurlSessionArchiveCodec.ArchivedRequest(
                            java.net.URI.create("https://gdmf.apple.com/v2/assets?token=secret"),
                            "GET",
                            Map.of(),
                            null,
                            60.0,
                            0));
            NsurlSessionProxyCodec.SessionMessage sm2 = new NsurlSessionProxyCodec.SessionMessage(
                    "com.apple.mobileassetd.ota", sessionUuid, 2L, 200L, watchLaunch);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_DATA_TASK_WITH_REQUEST, false, null,
                    UUID.randomUUID().toString(),
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeDataTaskWithRequest(
                            new NsurlSessionProxyCodec.DataTaskWithRequest(
                                    new NsurlSessionProxyCodec.TaskMessage(sm2, 1L),
                                    new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                    new NsurlSessionProxyCodec.ProxyRequest(reqArchive),
                                    1L)));
            NsurlSessionProxyCodec.SessionMessage sm3 = new NsurlSessionProxyCodec.SessionMessage(
                    "com.apple.mobileassetd.ota", sessionUuid, 3L, 200L, watchLaunch);
            proxy.onInboundMessage(
                    NsurlSessionProxyCodec.TYPE_RESUME_TASK, false, null,
                    UUID.randomUUID().toString(),
                    "UTunDelivery-Default-Default", 200, IdsControlChannelCrypto.PROTECTION_CLASS_D,
                    NsurlSessionProxyCodec.encodeResumeTask(
                            new NsurlSessionProxyCodec.ResumeTask(
                                    new NsurlSessionProxyCodec.TaskMessage(sm3, 1L), null)));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean sawCompleted = false;
            while (System.nanoTime() < deadline && !sawCompleted) {
                NsurlSessionProxySession.OutboundMessage out = proxy.pollOutbound();
                if (out == null) {
                    Thread.sleep(20);
                    continue;
                }
                try (out) {
                    if (out.pbType() == NsurlSessionProxyCodec.TYPE_TASK_COMPLETED) {
                        sawCompleted = true;
                    }
                }
            }
            assertTrue("Expected TaskCompleted after SSL failure", sawCompleted);
            String joined = String.join("\n", logs);
            assertTrue("Expected SSLHandshakeException/CertPathValidatorException in logs, got:\n" + joined,
                    joined.contains("SSLHandshakeException/CertPathValidatorException"));
            assertFalse(joined.contains("secret-cert"));
            assertFalse(joined.contains("token=secret"));
            assertFalse(joined.contains("user:pw"));
        }
    }

    @Test
    public void softwareUpdateCodecClassifiesSubError3ExtractsUnderlyingChainAndBoundsUtf8AndC1Controls()
            throws Exception {
        // Standalone SUBError 3 & 34 keep exact classification strings.
        assertEquals("Failed to download SU asset catalog",
                SoftwareUpdateCodec.classifyError("SUBError", 3L));
        assertEquals("Update requires companion update",
                SoftwareUpdateCodec.classifyError("SUBError", 34L));

        byte[] simpleSub3 = encodeNsError("SUBError", 3L, null);
        SoftwareUpdateCodec.ErrorInfo simpleInfo = SoftwareUpdateCodec.errorInfo(simpleSub3);
        assertEquals("SUBError", simpleInfo.domain());
        assertEquals(3L, simpleInfo.code());
        assertEquals("Failed to download SU asset catalog", simpleInfo.diagnostic());

        // URL origin sanitization edge cases
        assertEquals("https://gdmf.apple.com",
                SoftwareUpdateCodec.sanitizeUrlOrigin("https://user:pw@GDMF.APPLE.COM:443/v2/assets?token=secret#frag"));
        assertEquals("http://mesu.apple.com",
                SoftwareUpdateCodec.sanitizeUrlOrigin("http://mesu.apple.com:80/assets/com_apple_MobileAsset"));
        assertEquals("https://gdmf.apple.com:8443",
                SoftwareUpdateCodec.sanitizeUrlOrigin("https://gdmf.apple.com:8443/v2"));
        assertNull(SoftwareUpdateCodec.sanitizeUrlOrigin("https://gdmf.apple.com:0/v2"));
        assertNull(SoftwareUpdateCodec.sanitizeUrlOrigin("https://gdmf.apple.com:70000/v2"));
        assertNull(SoftwareUpdateCodec.sanitizeUrlOrigin("file:///etc/passwd"));
        assertNull(SoftwareUpdateCodec.sanitizeUrlOrigin("javascript:alert(1)"));
        assertNull(SoftwareUpdateCodec.sanitizeUrlOrigin("https://gdmf.apple.com/\nnewline"));

        // C0 + C1 control stripping and UTF-8 byte boundary truncation (Cyrillic, CJK, emoji)
        assertNull(SoftwareUpdateCodec.sanitizeBoundedText("\u0000\u0007\u007F\u0080\u0085\u009F   ", 384));
        assertEquals("a b c", SoftwareUpdateCodec.sanitizeBoundedText("a\u0085b\u0007c", 384));

        String cyrillic200 = "Б".repeat(200); // 400 UTF-8 bytes
        String cyrillicBounded = SoftwareUpdateCodec.sanitizeBoundedText(cyrillic200, 384);
        assertNotNull(cyrillicBounded);
        assertEquals(384, cyrillicBounded.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(192, cyrillicBounded.length());

        String cjk200 = "漢".repeat(200); // 600 UTF-8 bytes
        String cjkBounded = SoftwareUpdateCodec.sanitizeBoundedText(cjk200, 384);
        assertNotNull(cjkBounded);
        assertEquals(384, cjkBounded.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(128, cjkBounded.length());

        String emoji120 = "\uD83D\uDD12".repeat(120); // 480 UTF-8 bytes
        String emojiBounded = SoftwareUpdateCodec.sanitizeBoundedText(emoji120, 384);
        assertNotNull(emojiBounded);
        assertEquals(384, emojiBounded.getBytes(StandardCharsets.UTF_8).length);
        assertEquals(96, emojiBounded.codePointCount(0, emojiBounded.length()));

        // Nested SUBError 3 -> NSURLErrorDomain -1200 with failing URL, CFStream keys, quotes/backslashes, C1 control, and PII key
        byte[] nestedSub3 = buildNestedSubError3Archive();
        SoftwareUpdateCodec.ErrorInfo nestedInfo = SoftwareUpdateCodec.errorInfo(nestedSub3);
        assertEquals("SUBError", nestedInfo.domain());
        assertEquals(3L, nestedInfo.code());
        assertNotNull(nestedInfo.diagnostic());
        assertTrue(nestedInfo.diagnostic().startsWith("Failed to download SU asset catalog [underlying: "));
        assertTrue(nestedInfo.diagnostic().contains("NSURLErrorDomain:-1200"));
        assertTrue(nestedInfo.diagnostic().contains("cfStream=3/-9807"));
        assertTrue(nestedInfo.diagnostic().contains("origin=https://gdmf.apple.com"));
        assertFalse(nestedInfo.diagnostic().contains("token=secret"));
        assertFalse(nestedInfo.diagnostic().contains("user:pw"));
        assertFalse(nestedInfo.diagnostic().contains("SECRET-UDID"));
        assertTrue(nestedInfo.diagnostic().getBytes(StandardCharsets.UTF_8).length <= 384);
        for (int i = 0; i < nestedInfo.diagnostic().length(); ) {
            int cp = nestedInfo.diagnostic().codePointAt(i);
            assertFalse("Control char leaked in diagnostic: " + cp, Character.isISOControl(cp));
            i += Character.charCount(cp);
        }

        // describe() must include sanitized origin and withhold URL query/credentials
        String described = SoftwareUpdateCodec.describe(
                AppleBinaryPropertyList.encode(Map.of("MessageType", "ShowDownloadandPrepareError", "Error", nestedSub3)));
        assertTrue("describe must include sanitized origin: " + described,
                described.contains("origin=\"https://gdmf.apple.com\""));
        assertFalse(described.contains("token=secret"));
        assertFalse(described.contains("user:pw"));
        assertFalse(described.contains("SECRET-UDID"));

        // SoftwareUpdateSession.json() must properly JSON-escape quotes and backslashes in errorDiagnostic
        try (SoftwareUpdateSession session = new SoftwareUpdateSession(
                PAIR, EPOCH, "6.0.1", "17R604", temporary.newFolder().toPath())) {
            assertTrue(session.receive(
                    AppleBinaryPropertyList.encode(Map.of("MessageType", "ShowDownloadandPrepareError", "Error", nestedSub3)),
                    null, NOW));
            String json = session.json();
            Map<?, ?> decoded = (Map<?, ?>) BoundedJson.decode(json.getBytes(StandardCharsets.UTF_8), 8192);
            assertEquals("FAILED", decoded.get("phase"));
            assertEquals("SUBError", decoded.get("errorDomain"));
            assertEquals(nestedInfo.diagnostic(), decoded.get("errorDiagnostic"));
        }
    }

    // =========================================================================
    // Workstream 3A (#64): "local" iTunesStore placeholder filtering (zero-bypass)
    // =========================================================================

    @Test
    public void localITunesStorePlaceholderFilteredInSnapshotAndSyncWithoutBypassingRealAccounts() {
        byte[] localUser = "local".getBytes(StandardCharsets.UTF_8);
        byte[] localUpperUser = "LOCAL".getBytes(StandardCharsets.UTF_8);
        byte[] legacyLocalId = "iTunesLocal-421A04EA-479A-4E46-B49D-556F7144518D".getBytes(StandardCharsets.UTF_8);
        byte[] someDsid = "123456789".getBytes(StandardCharsets.UTF_8);
        byte[] someAltDsid = "001122-33-4444".getBytes(StandardCharsets.UTF_8);
        byte[] aliceEmail = "alice@icloud.test".getBytes(StandardCharsets.UTF_8);

        // Positive cases: watchOS 10.1.1 (hasDsid=true) + legacy ID with absent/local username
        try (var wos10Placeholder = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, false,
                     "LOCAL-UUID-1".getBytes(StandardCharsets.UTF_8),
                     localUser, someDsid, null);
             var legacyIdNoUser = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, false,
                     legacyLocalId, null, null, null);
             var legacyIdUpperLocal = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, false,
                     legacyLocalId, localUpperUser, null, null)) {
            assertTrue(wos10Placeholder.isLocalITunesStorePlaceholder());
            assertTrue(legacyIdNoUser.isLocalITunesStorePlaceholder());
            assertTrue(legacyIdUpperLocal.isLocalITunesStorePlaceholder());
        }

        // Negative zero-bypass cases: real accounts MUST NOT match
        try (var realEmailWithLegacyId = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, false,
                     legacyLocalId, aliceEmail, null, null);
             var authedLocal = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     true, false, false,
                     legacyLocalId, localUser, null, null);
             var primaryLocal = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, true, false,
                     legacyLocalId, localUser, null, null);
             var managedLocal = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, true,
                     legacyLocalId, localUser, null, null);
             var withAltDsid = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                     false, false, false,
                     legacyLocalId, localUser, someDsid, someAltDsid);
             var appleAccountLocal = new WatchAccountsInfoCodec.AccountRecord(
                     WatchAccountSyncCodec.ACCOUNT_TYPE_APPLE_ACCOUNT,
                     false, false, false,
                     legacyLocalId, localUser, null, null)) {
            assertFalse(realEmailWithLegacyId.isLocalITunesStorePlaceholder());
            assertFalse(authedLocal.isLocalITunesStorePlaceholder());
            assertFalse(primaryLocal.isLocalITunesStorePlaceholder());
            assertFalse(managedLocal.isLocalITunesStorePlaceholder());
            assertFalse(withAltDsid.isLocalITunesStorePlaceholder());
            assertFalse(appleAccountLocal.isLocalITunesStorePlaceholder());
            realEmailWithLegacyId.destroy();
            assertFalse(realEmailWithLegacyId.isLocalITunesStorePlaceholder());
        }

        // WatchAccountSession + WatchAccountSyncSession end-to-end filtering
        try (WatchAccountSession acct = new WatchAccountSession(PAIR, EPOCH);
             WatchAccountSyncSession sync = new WatchAccountSyncSession(PAIR, EPOCH)) {
            recordAccounts(acct, "REQ-LOCAL-ONLY", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                            false, false, false,
                            legacyLocalId, localUser, someDsid, null)));

            // Snapshot omits placeholder while retaining accountsObserved=true and raw hasIdentifier()
            assertTrue(acct.hasObservedAccounts());
            assertTrue(acct.snapshot().accounts().isEmpty());
            assertTrue(acct.hasIdentifier(legacyLocalId));

            // Push iTunesStore against "local"-only Watch -> NEW_ACCOUNT (zero conflict!)
            try (WatchAccountSyncIpcCodec.Request req = pushItunesReq("alice@icloud.test", "ALT-ALICE", "999001");
                 WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                assertEquals(WatchAccountSyncSession.PushResolution.Action.NEW_ACCOUNT, res.action());
                assertFalse(Arrays.equals(legacyLocalId, res.identifierUtf8()));
            }

            // Delete matching "local"'s DSID or without identity keys against "local"-only Watch -> must NOT target placeholder ID
            try (WatchAccountSyncIpcCodec.Request delByLocalDsid = deleteItunesReq(null, null, "123456789");
                 WatchAccountSyncIpcCodec.Request delNoKeys = noIdentityKeysItunesReq()) {
                byte[] resolved1 = sync.resolveDeleteIdentifier(acct, delByLocalDsid);
                byte[] resolved2 = sync.resolveDeleteIdentifier(acct, delNoKeys);
                try {
                    assertFalse(Arrays.equals(legacyLocalId, resolved1));
                    assertFalse(Arrays.equals(legacyLocalId, resolved2));
                } finally {
                    Arrays.fill(resolved1, (byte) 0);
                    Arrays.fill(resolved2, (byte) 0);
                }
            }

            // Placeholder + competing real unauthenticated expired account -> STILL CONFLICT
            byte[] bobId = "BOB-REAL-ID".getBytes(StandardCharsets.UTF_8);
            recordAccounts(acct, "REQ-LOCAL-PLUS-BOB", List.of(
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                            false, false, false,
                            legacyLocalId, localUser, someDsid, null),
                    new WatchAccountsInfoCodec.AccountRecord(
                            WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                            false, false, false,
                            bobId, "bob@icloud.test".getBytes(StandardCharsets.UTF_8),
                            "888002".getBytes(StandardCharsets.UTF_8), null)));
            assertEquals(1, acct.snapshot().accounts().size());
            try (WatchAccountSyncIpcCodec.Request req = pushItunesReq("alice@icloud.test", "ALT-ALICE", "999001");
                 WatchAccountSyncSession.PushResolution res = sync.resolvePushAction(acct, req)) {
                assertEquals(WatchAccountSyncSession.PushResolution.Action.CONFLICT, res.action());
            }

            // Delete without identity keys (size==1 fallback) or matching Bob when placeholder + 1 real account exist -> targets real account
            try (WatchAccountSyncIpcCodec.Request delNoKeys = noIdentityKeysItunesReq();
                 WatchAccountSyncIpcCodec.Request delBob = deleteItunesReq("bob@icloud.test", null, null)) {
                byte[] resolvedFallback = sync.resolveDeleteIdentifier(acct, delNoKeys);
                byte[] resolvedBob = sync.resolveDeleteIdentifier(acct, delBob);
                try {
                    assertArrayEquals(bobId, resolvedFallback);
                    assertArrayEquals(bobId, resolvedBob);
                } finally {
                    Arrays.fill(resolvedFallback, (byte) 0);
                    Arrays.fill(resolvedBob, (byte) 0);
                }
            }
        }
    }

    // =========================================================================
    // Workstream 3B (#64): Checkpoint lifecycle, NO_OVERLAP adaptation, Class-D fallback
    // =========================================================================

    @Test
    public void softwareUpdateCheckpointImmediateCompleteStickyIdleShowInstallErrorAndReset() throws Exception {
        // 1. Immediate COMPLETE + sticky across boot IDLE + cleared by ScanResult
        Path dir1 = temporary.newFolder().toPath();
        try (SoftwareUpdateSession beforeReboot = new SoftwareUpdateSession(PAIR, EPOCH, "26.2", "23S303", dir1)) {
            queryState(beforeReboot, 6, WatchInternetAndOtaTest.descriptor("24R365", true), NOW);
            String staleQueryId = UUID.randomUUID().toString();
            beforeReboot.queued(staleQueryId, beforeReboot.prepare("UPDATE_QUERY", NOW + 1));
            beforeReboot.prepare("UPDATE_INSTALL:24R365", NOW + 2);
            // pendingQueries must be cleared on UPDATE_INSTALL
            assertFalse(beforeReboot.receive(
                    AppleBinaryPropertyList.encode(Map.of("ManagerState", 1L, "Descriptor", WatchInternetAndOtaTest.nil())),
                    staleQueryId, NOW + 3));
        }
        assertTrue(Files.exists(dir1.resolve("watch-update-checkpoint.json")));

        try (SoftwareUpdateSession afterReboot = new SoftwareUpdateSession(PAIR, EPOCH, "27.0.1", "24R365", dir1)) {
            assertFalse("Checkpoint must be deleted immediately on matched boot build",
                    Files.exists(dir1.resolve("watch-update-checkpoint.json")));
            Map<?, ?> initialSnap = decodeSnapshot(afterReboot);
            assertEquals("COMPLETE", initialSnap.get("phase"));
            assertEquals(Boolean.TRUE, initialSnap.get("known"));
            assertEquals(Boolean.FALSE, initialSnap.get("installAttempted"));
            assertEquals("24R365", initialSnap.get("targetBuild"));

            // Boot-time IDLE ManagerState=1 reply must keep COMPLETE sticky and retain targetBuild
            queryState(afterReboot, 1, WatchInternetAndOtaTest.nil(), NOW + 10);
            Map<?, ?> afterIdleSnap = decodeSnapshot(afterReboot);
            assertEquals("COMPLETE", afterIdleSnap.get("phase"));
            assertEquals("24R365", afterIdleSnap.get("targetBuild"));

            // Explicit ScanResult clears sticky completion
            assertTrue(afterReboot.receive(
                    AppleBinaryPropertyList.encode(Map.of(
                            "MessageType", "ScanResult",
                            "Descriptor", WatchInternetAndOtaTest.nil(),
                            "Error", WatchInternetAndOtaTest.nil())),
                    null, NOW + 20));
            Map<?, ?> afterScanSnap = decodeSnapshot(afterReboot);
            assertEquals("IDLE", afterScanSnap.get("phase"));
            assertNull(afterScanSnap.get("targetBuild"));
        }

        // 2. ShowInstallError and failed InstallResult automatically clear checkpoint
        Path dir2 = temporary.newFolder().toPath();
        try (SoftwareUpdateSession s = new SoftwareUpdateSession(PAIR, EPOCH, "26.2", "23S303", dir2)) {
            queryState(s, 6, WatchInternetAndOtaTest.descriptor("24R365", true), NOW);
            s.prepare("UPDATE_INSTALL:24R365", NOW + 1);
            assertTrue(Files.exists(dir2.resolve("watch-update-checkpoint.json")));
            assertTrue(s.receive(
                    AppleBinaryPropertyList.encode(Map.of(
                            "MessageType", "ShowInstallError",
                            "Error", encodeNsError("SUBError", 12L, null))),
                    null, NOW + 2));
            assertEquals(Boolean.FALSE, decodeSnapshot(s).get("installAttempted"));
            assertFalse(Files.exists(dir2.resolve("watch-update-checkpoint.json")));

            // Re-submit install, then fail via InstallResult with Error
            queryState(s, 6, WatchInternetAndOtaTest.descriptor("24R365", true), NOW + 3);
            s.prepare("UPDATE_INSTALL:24R365", NOW + 4);
            assertTrue(Files.exists(dir2.resolve("watch-update-checkpoint.json")));
            assertTrue(s.receive(
                    AppleBinaryPropertyList.encode(Map.of(
                            "MessageType", "InstallResult",
                            "Error", encodeNsError("SUBError", 12L, null))),
                    null, NOW + 5));
            assertEquals(Boolean.FALSE, decodeSnapshot(s).get("installAttempted"));
            assertFalse(Files.exists(dir2.resolve("watch-update-checkpoint.json")));
        }

        // 3. UPDATE_RESET_CHECKPOINT validation & state/disk reset
        assertTrue(SoftwareUpdateSession.allows(SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND));
        assertTrue(OperationalCommandPolicy.isAllowed(SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND));
        Path dir3 = temporary.newFolder().toPath();
        try (SoftwareUpdateSession s = new SoftwareUpdateSession(PAIR, EPOCH, "26.2", "23S303", dir3)) {
            // Rejected when no unconfirmed checkpoint exists
            assertThrows(IllegalStateException.class,
                    () -> s.prepare(SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND, NOW));
            queryState(s, 6, WatchInternetAndOtaTest.descriptor("24R365", true), NOW + 1);
            s.prepare("UPDATE_INSTALL:24R365", NOW + 2);
            // Rejected in active phases (VERIFYING_RESTART, INSTALLING, DOWNLOADING_PREPARING, WAITING_PREPARATION, WAITING_INSTALLATION)
            for (int activeState : new int[]{4, 5, 7, 9, 10}) {
                queryState(s, activeState, WatchInternetAndOtaTest.descriptor("24R365", true), NOW + 10 + activeState);
                assertThrows("Must reject reset in state " + activeState,
                        IllegalStateException.class,
                        () -> s.prepare(SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND, NOW + 20 + activeState));
            }
            // Succeeds in PREPARED (6) with unconfirmed checkpoint
            queryState(s, 6, WatchInternetAndOtaTest.descriptor("24R365", true), NOW + 50);
            byte[] resetReq = s.prepare(SoftwareUpdateSession.RESET_CHECKPOINT_COMMAND, NOW + 51);
            assertEquals("QueryManagerState", SoftwareUpdateCodec.message(resetReq).get("MessageType"));
            assertFalse(Files.exists(dir3.resolve("watch-update-checkpoint.json")));
            Map<?, ?> snap = decodeSnapshot(s);
            assertEquals("CHECKING", snap.get("phase"));
            assertEquals(Boolean.FALSE, snap.get("installAttempted"));
        }
    }

    @Test
    public void idsCoordinatorAutoAdaptsNoOverlapPostOtaOnceAndFailsClosedOnUnverifiedOrRepeat() {
        // 1. Phone starts on IOS_26_2 (24..25), Watch upgraded to IOS_27_0_1 (26..27) -> auto-adapts once and reaches CONTROL_READY
        try (IdsModernTestRig.ModernSide phone = phone(true);
             IdsModernTestRig.ModernSide watch = watch()) {
            phone.coordinator.useProfile(CompanionProtocolProfile.IOS_26_2);
            watch.coordinator.useProfile(CompanionProtocolProfile.IOS_27_0_1);
            try (var start = phone.coordinator.startControl();
                 var exchanged = pump(phone, watch, start)) {
                assertEquals(1, exchanged.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_PROFILE_MISMATCH));
                assertEquals(1, exchanged.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY));
                assertEquals(1, exchanged.count("watch", IdsModernSessionCoordinator.EventType.CONTROL_READY));
                assertEquals(CompanionProtocolProfile.IOS_27_0_1, phone.coordinator.profile());
                assertTrue(phone.coordinator.profileAdaptationAttempted);
            }
        }

        // 2. Unverified future peer Hello (min=28, max=29) fails closed immediately without adaptation
        try (IdsModernTestRig.ModernSide phone = phone(true);
             IdsModernTestRig.ModernSide watch = watch()) {
            phone.coordinator.useProfile(CompanionProtocolProfile.IOS_26_2);
            watch.coordinator.useProfile(CompanionProtocolProfile.IOS_26_2);
            try (var start = phone.coordinator.startControl();
                 var handshaked = pump(phone, watch, start)) {
                assertEquals(1, handshaked.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY));
            }
            // Reset control session connection and inject unverified future Hello (28..29) directly
            phone.coordinator.control.resetConnection();
            var futureHello = new IdsControlChannelCodec.HelloMessage(
                    "5", "Watch OS", "28.0", "25R100", "Watch8,3",
                    29, 28, 29, UUID.randomUUID(), UUID.randomUUID(), 0x3ffL, 40);
            byte[] framedFuture = IdsControlChannelCodec.encodeFramed(futureHello);
            try (var out = new IdsModernSessionCoordinator.OutputBuilder()) {
                IllegalArgumentException futureErr = assertThrows(IllegalArgumentException.class,
                        () -> phone.coordinator.controlExchange.acceptControlBytes(framedFuture, out));
                assertTrue(futureErr.getMessage().contains("no compatible version"));
                assertFalse("Unverified future version must not trigger adaptation",
                        phone.coordinator.profileAdaptationAttempted);
            } finally {
                futureHello.destroy();
                Arrays.fill(framedFuture, (byte) 0);
            }
        }
        // 3. Repeat NO_OVERLAP after adaptation budget exhausted fails closed (strict 1-attempt cap)
        try (IdsModernTestRig.ModernSide phone = phone(true);
             IdsModernTestRig.ModernSide watch = watch()) {
            phone.coordinator.useProfile(CompanionProtocolProfile.IOS_26_2);
            watch.coordinator.useProfile(CompanionProtocolProfile.IOS_27_0_1);
            phone.coordinator.profileAdaptationAttempted = true;
            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> {
                try (var start = phone.coordinator.startControl();
                     var ignored = pump(phone, watch, start)) {
                    // unreachable
                }
            });
            assertTrue(thrown.getMessage().contains("no compatible version"));
        }
    }

    @Test
    public void idsCoordinatorLegacyS3ClassCControlFallsBackToIncomingClassDControlAfterOta() {
        List<String> diagLogs = new ArrayList<>();
        var previousLogger = IdsModernSessionCoordinator.diagnosticLogger;
        IdsModernSessionCoordinator.diagnosticLogger = diagLogs::add;
        try (IdsModernTestRig.ModernSide phone = phone(true);
             IdsModernTestRig.ModernSide watch = watch()) {
            phone.coordinator.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
            watch.coordinator.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
            // Phone assumes stored watchOS 6-8 build (Class-C control); Watch upgraded to watchOS 9+ (Class-D control).
            phone.coordinator.configureLegacyS3ServiceConnector(true, true);
            assertTrue(phone.coordinator.isLegacyS3ControlOnClassC());

            // Phone starts an orphaned Class-C control attempt, then Watch opens Class-D control.
            try (var phoneStart = phone.coordinator.startControl();
                 var watchStart = watch.coordinator.startControl();
                 var exchanged = pump(watch, phone, watchStart)) {
                assertFalse("Legacy S3 Class-C control override must be cleared after Class-D fallback",
                        phone.coordinator.isLegacyS3ControlOnClassC());
                assertEquals(1, exchanged.count("phone", IdsModernSessionCoordinator.EventType.CONTROL_READY));
                assertEquals(1, exchanged.count("watch", IdsModernSessionCoordinator.EventType.CONTROL_READY));
                assertTrue(diagLogs.stream().anyMatch(m -> m.contains("switching to Class-D control")));
            }
        } finally {
            IdsModernSessionCoordinator.diagnosticLogger = previousLogger;
        }
    }

    @Test
    public void idsDeviceInfoExchangeCanUpdateProfileReflectsLifecycle() {
        IdsMessageProtectionIdentity local = IdsMessageProtectionIdentity.generate(new SecureRandom());
        byte[] bundle = local.publicBundle();
        try (IdsDeviceInfoExchange ex = new IdsDeviceInfoExchange(
                bundle, UUID.randomUUID().toString(), UUID.randomUUID().toString(), false)) {
            assertTrue(ex.canUpdateProfile());
            ex.useProfile(CompanionProtocolProfile.IOS_27_0_1);
            assertTrue(ex.canUpdateProfile());
            assertNotNull(ex.begin());
            assertFalse(ex.canUpdateProfile());
            assertThrows(IllegalStateException.class, () -> ex.useProfile(CompanionProtocolProfile.IOS_26_6));
        } finally {
            Arrays.fill(bundle, (byte) 0);
            local.close();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static byte[] buildFe25SetupAd(byte[] id4, byte[] meta7) {
        byte[] setupData = new byte[1 + id4.length + meta7.length];
        setupData[0] = 0x20; // headerVersion 1 (bits 7..5 = 0b001)
        System.arraycopy(id4, 0, setupData, 1, id4.length);
        System.arraycopy(meta7, 0, setupData, 5, meta7.length);
        byte[] ad = new byte[5 + setupData.length];
        ad[0] = (byte) (4 + setupData.length);
        ad[1] = 0x16;
        ad[2] = 0x25;
        ad[3] = (byte) 0xFE;
        ad[4] = 0x06; // Watch Setup subtype 6
        System.arraycopy(setupData, 0, ad, 5, setupData.length);
        return ad;
    }

    private static byte[] encodeSessionConfig(String identifier) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        LinkedHashMap<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("identifier", new AppleBinaryPropertyList.Uid(2));
        cfg.put("discretionary", Boolean.FALSE);
        cfg.put("_ignoreDidReceiveResponseDisposition", Boolean.TRUE);
        cfg.put("_IDSMessageTimeout", 50L);
        cfg.put("$class", new AppleBinaryPropertyList.Uid(3));
        objects.add(cfg);
        objects.add(identifier);
        objects.add(Map.of(
                "$classname", "__NSCFBackgroundSessionConfiguration",
                "$classes", List.of("__NSCFBackgroundSessionConfiguration", "NSURLSessionConfiguration", "NSObject")));
        return AppleBinaryPropertyList.encode(Map.of(
                "$version", 100000L,
                "$archiver", "NSKeyedArchiver",
                "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1)),
                "$objects", objects));
    }

    private static byte[] completeNameAd(String name) {
        byte[] utf8 = name.getBytes(StandardCharsets.UTF_8);
        byte[] ad = new byte[2 + utf8.length];
        ad[0] = (byte) (1 + utf8.length);
        ad[1] = 0x09;
        System.arraycopy(utf8, 0, ad, 2, utf8.length);
        return ad;
    }

    private static byte[] encodeNsError(String domain, long code, String localizedDescription) {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$class", new AppleBinaryPropertyList.Uid(2));
        root.put("NSDomain", new AppleBinaryPropertyList.Uid(3));
        root.put("NSCode", code);
        objects.add(root);
        objects.add(Map.of("$classname", "NSError", "$classes", List.of("NSError", "NSObject")));
        objects.add(domain);
        if (localizedDescription != null) {
            root.put("NSUserInfo", new AppleBinaryPropertyList.Uid(4));
            objects.add(Map.of(
                    "$class", new AppleBinaryPropertyList.Uid(5),
                    "NS.keys", List.of(new AppleBinaryPropertyList.Uid(6)),
                    "NS.objects", List.of(new AppleBinaryPropertyList.Uid(7))));
            objects.add(Map.of("$classname", "NSDictionary", "$classes", List.of("NSDictionary", "NSObject")));
            objects.add("NSLocalizedDescription");
            objects.add(localizedDescription);
        }
        return AppleBinaryPropertyList.encode(Map.of(
                "$archiver", "NSKeyedArchiver",
                "$version", 100000L,
                "$objects", objects,
                "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
    }

    private static byte[] buildNestedSubError3Archive() {
        List<Object> objects = new ArrayList<>();
        objects.add("$null");
        // 1: root NSError (SUBError 3)
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$class", new AppleBinaryPropertyList.Uid(2));
        root.put("NSDomain", new AppleBinaryPropertyList.Uid(3));
        root.put("NSCode", 3L);
        root.put("NSUserInfo", new AppleBinaryPropertyList.Uid(4));
        objects.add(root);
        // 2: NSError class
        objects.add(Map.of("$classname", "NSError", "$classes", List.of("NSError", "NSObject")));
        // 3: SUBError
        objects.add("SUBError");
        // 4: root NSUserInfo
        objects.add(Map.of(
                "$class", new AppleBinaryPropertyList.Uid(5),
                "NS.keys", List.of(
                        new AppleBinaryPropertyList.Uid(6),
                        new AppleBinaryPropertyList.Uid(7)),
                "NS.objects", List.of(
                        new AppleBinaryPropertyList.Uid(8),
                        new AppleBinaryPropertyList.Uid(9))));
        // 5: NSDictionary class
        objects.add(Map.of("$classname", "NSDictionary", "$classes", List.of("NSDictionary", "NSObject")));
        // 6,7: keys
        objects.add("NSUnderlyingError");
        objects.add("DeviceIdentifier");
        // 8: nested NSURLErrorDomain -1200
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("$class", new AppleBinaryPropertyList.Uid(2));
        inner.put("NSDomain", new AppleBinaryPropertyList.Uid(10));
        inner.put("NSCode", -1200L);
        inner.put("NSUserInfo", new AppleBinaryPropertyList.Uid(11));
        objects.add(inner);
        // 9: sensitive identifier that must never leak
        objects.add("SECRET-UDID-9999");
        // 10: NSURLErrorDomain
        objects.add("NSURLErrorDomain");
        // 11: inner NSUserInfo
        objects.add(Map.of(
                "$class", new AppleBinaryPropertyList.Uid(5),
                "NS.keys", List.of(
                        new AppleBinaryPropertyList.Uid(12),
                        new AppleBinaryPropertyList.Uid(13),
                        new AppleBinaryPropertyList.Uid(14),
                        new AppleBinaryPropertyList.Uid(15)),
                "NS.objects", List.of(
                        3L,
                        -9807L,
                        new AppleBinaryPropertyList.Uid(16),
                        new AppleBinaryPropertyList.Uid(17))));
        // 12..15: inner keys
        objects.add("_kCFStreamErrorDomainKey");
        objects.add("_kCFStreamErrorCodeKey");
        objects.add("NSErrorFailingURLStringKey");
        objects.add("NSLocalizedDescription");
        // 16: failing URL with credentials, path, query, fragment
        objects.add("https://user:pw@GDMF.APPLE.COM:443/v2/assets?token=secret#frag");
        // 17: description with quotes, backslashes, and C1 control char
        objects.add("SSL \"handshake\" \\path\u0085failed");

        return AppleBinaryPropertyList.encode(Map.of(
                "$archiver", "NSKeyedArchiver",
                "$version", 100000L,
                "$objects", objects,
                "$top", Map.of("root", new AppleBinaryPropertyList.Uid(1))));
    }

    private static void recordAccounts(
            WatchAccountSession acct, String reqId, List<WatchAccountsInfoCodec.AccountRecord> records) {
        UUID requestId = UUID.randomUUID();
        acct.markAccountsRequestSent(requestId, reqId, 100L);
        try (WatchAccountsInfoCodec.ParsedAccountsInfoResponse parsed =
                     new WatchAccountsInfoCodec.ParsedAccountsInfoResponse(records, null)) {
            assertTrue(acct.recordAccountsInfoResponse(reqId, parsed, NOW).matched());
        }
    }

    private static WatchAccountSyncIpcCodec.Request pushItunesReq(
            String appleId, String altDsid, String dsid) {
        return new WatchAccountSyncIpcCodec.Request(
                PAIR,
                EPOCH,
                UUID.randomUUID(),
                60_000L,
                WatchAccountSyncIpcCodec.Operation.PUSH_ITUNES_STORE,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                false,
                null,
                appleId.getBytes(StandardCharsets.UTF_8),
                altDsid == null ? null : altDsid.getBytes(StandardCharsets.UTF_8),
                dsid == null ? null : dsid.getBytes(StandardCharsets.UTF_8),
                null,
                null,
                null,
                "pet-tok".getBytes(StandardCharsets.UTF_8),
                null,
                null);
    }

    private static WatchAccountSyncIpcCodec.Request noIdentityKeysItunesReq() {
        return new WatchAccountSyncIpcCodec.Request(
                PAIR,
                EPOCH,
                UUID.randomUUID(),
                60_000L,
                WatchAccountSyncIpcCodec.Operation.CANCEL_PROMPT,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                false,
                UUID.randomUUID(),
                null, null, null, null, null, null, null, null, null);
    }

    private static WatchAccountSyncIpcCodec.Request deleteItunesReq(
            String appleId, String altDsid, String dsid) {
        return new WatchAccountSyncIpcCodec.Request(
                PAIR,
                EPOCH,
                UUID.randomUUID(),
                60_000L,
                WatchAccountSyncIpcCodec.Operation.DELETE_ACCOUNT,
                WatchAccountSyncCodec.ACCOUNT_TYPE_ITUNES_STORE,
                false,
                null,
                appleId == null ? null : appleId.getBytes(StandardCharsets.UTF_8),
                altDsid == null ? null : altDsid.getBytes(StandardCharsets.UTF_8),
                dsid == null ? null : dsid.getBytes(StandardCharsets.UTF_8),
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static void queryState(
            SoftwareUpdateSession session, int state, byte[] descriptor, long now) throws Exception {
        String id = UUID.randomUUID().toString();
        session.queued(id, session.prepare("UPDATE_QUERY", now));
        assertTrue(session.receive(
                AppleBinaryPropertyList.encode(Map.of("ManagerState", (long) state, "Descriptor", descriptor)),
                id, now));
    }

    private static Map<?, ?> decodeSnapshot(SoftwareUpdateSession session) {
        return (Map<?, ?>) BoundedJson.decode(session.json().getBytes(StandardCharsets.UTF_8), 8192);
    }

    private static OrdinaryIkeAuth.PeerMaterial peerMaterialFrom(
            AppleNetworkRelayPairingMaterial material) {
        byte[] identity = material.identityPayload();
        byte[] classD = material.classDPublicKeysPayload();
        byte[] classC = material.classCPublicKeysPayload();
        try {
            return OrdinaryIkeAuth.PeerMaterial.fromPairingPayloads(identity, classD, classC);
        } finally {
            BridgeTestBytes.wipe(identity);
            BridgeTestBytes.wipe(classD);
            BridgeTestBytes.wipe(classC);
        }
    }
}
