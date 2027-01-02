package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class CompanionProfileTest {

    // --- CompanionProtocolProfileTest ---

    @Test public void selectionUsesPeerProtocolNotModelAndRejectsUnverifiedFutureVersions() {
            for (int version = 13; version <= 16; version++) {
                assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, CompanionProtocolProfile.forPeerMaximum(version));
            }
            for (int version = 17; version <= 22; version++) {
                assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, CompanionProtocolProfile.forPeerMaximum(version));
                assertTrue(CompanionProtocolProfile.IOS_LEGACY_S3.accepts(version));
            }
            assertEquals(CompanionProtocolProfile.IOS_18_6, CompanionProtocolProfile.forPeerMaximum(23));
            assertTrue(CompanionProtocolProfile.IOS_18_6.accepts(23));
            assertTrue(CompanionProtocolProfile.IOS_18_6.accepts(24));
            assertFalse(CompanionProtocolProfile.IOS_18_6.accepts(22));
            assertFalse(CompanionProtocolProfile.IOS_18_6.accepts(25));
            assertFalse(CompanionProtocolProfile.IOS_18_6.usesCompatibility21Bulletins());
            assertTrue(CompanionProtocolProfile.IOS_18_6.supportsDirectMsgInfo());
            assertEquals(CompanionProtocolProfile.IOS_26_2, CompanionProtocolProfile.forPeerMaximum(24));
            assertTrue(CompanionProtocolProfile.IOS_26_2.accepts(24));
            assertTrue(CompanionProtocolProfile.IOS_26_2.accepts(25));
            assertFalse(CompanionProtocolProfile.IOS_26_2.accepts(23));
            assertFalse(CompanionProtocolProfile.IOS_26_2.accepts(26));
            assertFalse(CompanionProtocolProfile.IOS_26_2.usesCompatibility21Bulletins());
            assertEquals(CompanionProtocolProfile.IOS_26_6, CompanionProtocolProfile.forPeerMaximum(25));
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, CompanionProtocolProfile.forPeerMaximum(26));
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, CompanionProtocolProfile.forPeerMaximum(27));
            assertThrows(IllegalArgumentException.class, () -> CompanionProtocolProfile.forPeerMaximum(0));
            assertThrows(IllegalArgumentException.class, () -> CompanionProtocolProfile.forPeerMaximum(12));
            assertThrows(IllegalArgumentException.class, () -> CompanionProtocolProfile.forPeerMaximum(28));
        }

    @Test public void legacyS3Pre8AndStandardProfilesMatchVerifiedContracts() {
            UUID instance = UUID.randomUUID(), device = UUID.randomUUID();
            var pre8 = CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8;
            assertEquals(13, pre8.minimum);
            assertEquals(26, pre8.maximum);
            assertEquals(17, pre8.serviceMinimum);
            for (int accepted : new int[]{13, 15, 16, 17, 26}) {
                assertTrue("IOS_LEGACY_S3_PRE_8 should accept " + accepted, pre8.accepts(accepted));
            }
            assertFalse(pre8.accepts(12));
            assertFalse(pre8.accepts(27));
            assertTrue(pre8.usesCompatibility21Bulletins());
            assertFalse(pre8.supportsDirectMsgInfo());
            var pre8Hello = pre8.hello(instance, device, true);
            try {
                assertEquals(0x3ffL, pre8Hello.capabilityFlags);
                assertEquals(0L, pre8Hello.capabilityFlags & 0x800L);
                assertEquals(17, pre8Hello.serviceMinCompatibilityVersion);
                assertEquals(13, pre8Hello.minCompatibilityVersion);
                assertEquals(26, pre8Hello.maxCompatibilityVersion);
            } finally { pre8Hello.destroy(); }
            assertEquals(345, pre8.capabilities().length);
            assertArrayEquals(PhoneCapabilityUuids26_6.VALUES, pre8.capabilities());

            var s3 = CompanionProtocolProfile.IOS_LEGACY_S3;
            assertEquals(17, s3.minimum);
            assertEquals(26, s3.maximum);
            assertEquals(17, s3.serviceMinimum);
            assertTrue(s3.supportsDirectMsgInfo());
            assertTrue(s3.usesCompatibility21Bulletins());
            var s3Hello = s3.hello(instance, device, true);
            try {
                assertEquals(0xbffL, s3Hello.capabilityFlags);
                assertEquals(17, s3Hello.serviceMinCompatibilityVersion);
                assertEquals(17, s3Hello.minCompatibilityVersion);
                assertEquals(26, s3Hello.maxCompatibilityVersion);
            } finally { s3Hello.destroy(); }
        }

    @Test public void verified18_6HelloCapabilitiesAndPeerRangeResolution() {
            UUID instance = UUID.randomUUID(), device = UUID.randomUUID();
            var profile = CompanionProtocolProfile.IOS_18_6;
            assertEquals("18.6", profile.version);
            assertEquals("22G86", profile.build);
            assertEquals(23, profile.minimum);
            assertEquals(24, profile.maximum);
            assertEquals(20, profile.serviceMinimum);
            var indirectHello = profile.hello(instance, device, false);
            try {
                assertEquals("5", indirectHello.controlChannelVersion);
                assertEquals(24, indirectHello.pairingProtocolVersion);
                assertEquals(23, indirectHello.minCompatibilityVersion);
                assertEquals(24, indirectHello.maxCompatibilityVersion);
                assertEquals(0x2ffL, indirectHello.capabilityFlags);
                assertEquals(20, indirectHello.serviceMinCompatibilityVersion);
                assertEquals("18.6", indirectHello.productVersion);
                assertEquals("22G86", indirectHello.productBuildVersion);
            } finally { indirectHello.destroy(); }
            var directHello = profile.hello(instance, device, true);
            try {
                assertEquals(0xaffL, directHello.capabilityFlags);
            } finally { directHello.destroy(); }
            assertEquals(345, profile.capabilities().length);
            assertArrayEquals(PhoneCapabilityUuids26_6.VALUES, profile.capabilities());
            assertEquals("18.6", profile.idsPrivateDeviceData(device.toString()).get("pv"));
            assertEquals("22G86", profile.idsPrivateDeviceData(device.toString()).get("pb"));

            assertTrue(profile.acceptsRange(23, 23));
            assertTrue(profile.acceptsRange(22, 23));
            assertTrue(profile.acceptsRange(24, 25));
            assertFalse(profile.acceptsRange(25, 26));
            assertFalse(profile.acceptsRange(0, 24));
            assertFalse(profile.acceptsRange(24, 23));

            assertEquals(CompanionProtocolProfile.IOS_18_6, CompanionProtocolProfile.forPeerRangeOrNull(23, 23));
            assertEquals(CompanionProtocolProfile.IOS_26_2, CompanionProtocolProfile.forPeerRangeOrNull(24, 24));
            assertEquals(CompanionProtocolProfile.IOS_26_6, CompanionProtocolProfile.forPeerRangeOrNull(25, 25));
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, CompanionProtocolProfile.forPeerRangeOrNull(26, 27));
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, CompanionProtocolProfile.forPeerRangeOrNull(27, 27));
            assertEquals(CompanionProtocolProfile.IOS_27_0_1, CompanionProtocolProfile.forPeerRangeOrNull(25, 28));
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3, CompanionProtocolProfile.forPeerRangeOrNull(17, 22));
            assertEquals(CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8, CompanionProtocolProfile.forPeerRangeOrNull(13, 16));
            assertNull(CompanionProtocolProfile.forPeerRangeOrNull(0, 0));
            assertNull(CompanionProtocolProfile.forPeerRangeOrNull(-1, 25));
            assertNull(CompanionProtocolProfile.forPeerRangeOrNull(26, 25));
            assertNull(CompanionProtocolProfile.forPeerRangeOrNull(12, 12));
            assertNull(CompanionProtocolProfile.forPeerRangeOrNull(28, 29));
        }

    @Test public void verified26_2HelloAndDeviceInfoDescribeTheSameReferenceBuild() {
            UUID instance = UUID.randomUUID(), device = UUID.randomUUID();
            var profile = CompanionProtocolProfile.IOS_26_2;
            var hello = profile.hello(instance, device, false);
            try {
                assertEquals("5", hello.controlChannelVersion);
                assertEquals(25, hello.pairingProtocolVersion);
                assertEquals(24, hello.minCompatibilityVersion);
                assertEquals(25, hello.maxCompatibilityVersion);
                assertEquals(0x3ffL, hello.capabilityFlags);
                assertEquals(31, hello.serviceMinCompatibilityVersion);
                assertEquals("26.2", hello.productVersion);
                assertEquals("23C54", hello.productBuildVersion);
                assertEquals("26.2", profile.idsPrivateDeviceData(device.toString()).get("pv"));
                assertEquals("23C54", profile.idsPrivateDeviceData(device.toString()).get("pb"));
                assertEquals(device.toString().toUpperCase(java.util.Locale.ROOT), profile.idsPrivateDeviceData(device.toString()).get("u"));
            } finally { hello.destroy(); }
        }

    @Test public void verified27HelloAndDeviceInfoDescribeTheSameReferenceBuild() {
            UUID instance = UUID.randomUUID(), device = UUID.randomUUID();
            var profile = CompanionProtocolProfile.IOS_27_0_1;
            var hello = profile.hello(instance, device, true);
            try {
                assertEquals("5", hello.controlChannelVersion);
                assertEquals(27, hello.pairingProtocolVersion);
                assertEquals(26, hello.minCompatibilityVersion);
                assertEquals(27, hello.maxCompatibilityVersion);
                assertEquals(40, hello.serviceMinCompatibilityVersion);
                assertEquals("24A446", hello.productBuildVersion);
                assertEquals("27.0.1", profile.idsPrivateDeviceData(device.toString()).get("pv"));
                assertEquals(hello.productBuildVersion, profile.idsPrivateDeviceData(device.toString()).get("pb"));
                assertEquals(device.toString().toUpperCase(java.util.Locale.ROOT), profile.idsPrivateDeviceData(device.toString()).get("u"));
            } finally { hello.destroy(); }
        }

    @Test public void idsProfileIsFrozenOnceHelloHasBeenSent() {
            try (var control = IdsControlChannelSession.createDefaultPaired(new SecureRandom(),
                    UUID.randomUUID().toString(), true, IdsServiceMapState.APPLE_FIRST_STREAM_ID)) {
                control.useProfile(CompanionProtocolProfile.IOS_27_0_1);
                byte[] bytes = control.startHello();
                assertTrue(bytes.length > 0);
                assertThrows(IllegalStateException.class, () -> control.useProfile(CompanionProtocolProfile.IOS_26_6));
                java.util.Arrays.fill(bytes, (byte) 0);
            }
        }

    @Test public void pairingModeUsesTheSelectedRangeWithoutExpandingLegacyRange() {
            var current = NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 27, CompanionProtocolProfile.IOS_27_0_1);
            try {
                assertEquals(Integer.valueOf(26), current.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(27), current.phonePairingProtocolVersionMax);
            } finally { current.destroy(); }
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.modernIos26_6(0, 27));
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 25, CompanionProtocolProfile.IOS_27_0_1));

            var ios262 = NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 24, CompanionProtocolProfile.IOS_26_2);
            try {
                assertEquals(Integer.valueOf(24), ios262.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(25), ios262.phonePairingProtocolVersionMax);
                assertEquals(Integer.valueOf(24), ios262.watchPairingProtocolVersion);
            } finally { ios262.destroy(); }
            var legacy24 = NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 24, CompanionProtocolProfile.IOS_LEGACY_S3);
            try {
                assertEquals(Integer.valueOf(17), legacy24.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(26), legacy24.phonePairingProtocolVersionMax);
                assertEquals(Integer.valueOf(24), legacy24.watchPairingProtocolVersion);
            } finally { legacy24.destroy(); }
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 23, CompanionProtocolProfile.IOS_26_2));
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 26, CompanionProtocolProfile.IOS_26_2));

            var pre8v15 = NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 15, CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8);
            try {
                assertEquals(Integer.valueOf(13), pre8v15.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(26), pre8v15.phonePairingProtocolVersionMax);
                assertEquals(Integer.valueOf(15), pre8v15.watchPairingProtocolVersion);
            } finally { pre8v15.destroy(); }
            var pre8v16 = NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 16, CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8);
            try {
                assertEquals(Integer.valueOf(13), pre8v16.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(26), pre8v16.phonePairingProtocolVersionMax);
                assertEquals(Integer.valueOf(16), pre8v16.watchPairingProtocolVersion);
            } finally { pre8v16.destroy(); }
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 12, CompanionProtocolProfile.IOS_LEGACY_S3_PRE_8));
            assertThrows(IllegalArgumentException.class, () -> NanoRegistryClassDCodec.PairingModeRequest.forProfile(0, 16, CompanionProtocolProfile.IOS_LEGACY_S3));
        }

    @Test public void newCapabilitiesDoNotInventFeatureGatedHealthOrAudioSupport() {
            var values = java.util.Set.of(CompanionProtocolProfile.IOS_27_0_1.capabilities());
            assertEquals(346, values.size());
            assertTrue(values.contains("a781cb9f-7992-4ee7-a6ba-723b6fb0b65e"));
            assertFalse(values.contains("282f1ee6-a144-4106-affb-2bdb5b59fd0d"));
            assertFalse(values.contains("d2f9b521-e715-4a96-94f9-19c209511ee5"));
            assertFalse(values.contains("704c505e-d459-42a9-b3b1-81b4cfa5911d"));
            assertEquals(345, CompanionProtocolProfile.IOS_26_6.capabilities().length);
            assertEquals(345, CompanionProtocolProfile.IOS_26_2.capabilities().length);
            assertArrayEquals(PhoneCapabilityUuids26_6.VALUES, CompanionProtocolProfile.IOS_26_2.capabilities());
        }

    @Test public void legacyS3DeferredProductStartsAndValidatesObservedSnapshot() {
            var adapter = AppleWatchInitialSetupIdsAdapter.forLegacyS3(1L, null, 21);
            adapter.useProfile(CompanionProtocolProfile.IOS_LEGACY_S3);
            var actions = adapter.startAfterIdsDataReady();
            assertEquals(1, actions.size());
            assertEquals(AppleWatchInitialSetupIdsAdapter.ActionType.SEND_COMPATIBILITY_STATE, actions.get(0).type);
            var msg = actions.get(0).compatibilityMessage(CompanionProtocolProfile.IOS_LEGACY_S3);
            try {
                assertEquals(Integer.valueOf(17), msg.phonePairingProtocolVersionMin);
                assertEquals(Integer.valueOf(26), msg.phonePairingProtocolVersionMax);
            } finally {
                msg.destroy();
            }
            var watchId = WatchPairingIdentity.deferredLegacyS3();
            assertTrue(watchId.acceptSnapshot("Watch5,11", "MKT93", 0x1234L));
            assertFalse(watchId.acceptSnapshot("Watch5,12", "MKT93", 0x1234L));
        }

    // --- IosCompanionProfile26_6Test ---

    private static final UUID INSTANCE =
                UUID.fromString(
                        "00112233-4455-6677-8899-aabbccddeeff");

    private static final UUID DEVICE =
                UUID.fromString(
                        "10213243-5465-7687-98a9-bacbdcedfe0f");

    @Test
        public void ordinaryPairingProfileOmitsNativeTinkerFlag() {
            IdsControlChannelCodec.HelloMessage hello =
                    IosCompanionProfile26_6.hello(
                            INSTANCE,
                            DEVICE,
                            false,
                            false,
                            true);
            try {
                assertEquals(
                        "5",
                        hello.controlChannelVersion);
                assertEquals(
                        "iPhone OS",
                        hello.productName);
                assertEquals(
                        "26.6",
                        hello.productVersion);
                assertEquals(
                        "23G71",
                        hello.productBuildVersion);
                assertEquals(
                        "iPhone18,1",
                        hello.model);
                assertEquals(
                        "V53AP",
                        IosCompanionProfile26_6.HW_MODEL_STRING);
                assertEquals(
                        0x8150L,
                        IosCompanionProfile26_6.CHIP_ID);
                assertEquals(
                        "iPhone 17 Pro",
                        IosCompanionProfile26_6.MARKETING_PRODUCT_NAME);
                assertEquals(
                        3,
                        IosCompanionProfile26_6.SCREEN_SCALE);
                assertEquals(
                        0,
                        IosCompanionProfile26_6.RELEASE_TYPE);
                assertEquals(
                        345,
                        IosCompanionProfile26_6.PHONE_CAPABILITY_UUIDS.length);
                assertEquals(
                        "02168e84-5dd8-4b19-9204-a79f04b33a32",
                        IosCompanionProfile26_6.PHONE_CAPABILITY_UUIDS[0]);
                assertEquals(
                        "d0482616-cc61-4bf7-9123-cb12db9c1784",
                        IosCompanionProfile26_6.PHONE_CAPABILITY_UUIDS[
                                IosCompanionProfile26_6.PHONE_CAPABILITY_UUIDS.length
                                        - 1]);
                assertEquals(
                        26,
                        hello.pairingProtocolVersion);
                assertEquals(
                        25,
                        hello.minCompatibilityVersion);
                assertEquals(
                        26,
                        hello.maxCompatibilityVersion);
                assertEquals(
                        INSTANCE,
                        hello.instanceId);
                assertEquals(
                        DEVICE,
                        hello.deviceUniqueId);
                assertEquals(
                        0x3ff,
                        hello.capabilityFlags);
                assertEquals(
                        32,
                        hello.serviceMinCompatibilityVersion);
            } finally {
                hello.destroy();
            }
        }

    @Test
        public void directMessagingAndNonDefaultRulesAreIndependent() {
            IdsControlChannelCodec.HelloMessage direct =
                    IosCompanionProfile26_6.hello(
                            INSTANCE,
                            DEVICE,
                            false,
                            true,
                            true);
            IdsControlChannelCodec.HelloMessage nonDefault =
                    IosCompanionProfile26_6.hello(
                            INSTANCE,
                            DEVICE,
                            false,
                            true,
                            false);
            try {
                assertEquals(
                        0xbff,
                        direct.capabilityFlags);
                assertEquals(
                        0x3ff,
                        nonDefault.capabilityFlags);
                assertEquals(
                        new UUID(
                                0,
                                0),
                        nonDefault.deviceUniqueId);
            } finally {
                direct.destroy();
                nonDefault.destroy();
            }
        }

    @Test
        public void normalLinkRejectsMissingOrNonCanonicalIdsIdentity() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IosCompanionProfile26_6.normalLink(
                            null));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> IosCompanionProfile26_6.normalLink(
                            "10213243-5465-7687-98A9-BACBDCEDFE0F"));
        }

    @Test
        public void privateDeviceDataUniqueIdMatchesHelloDeviceIdentity() {
            // watchOS indexes account devices by private-data "u" and matches it
            // against the Hello TLV5 deviceUniqueId; the two must be one identity.
            IdsControlChannelCodec.HelloMessage hello =
                    IosCompanionProfile26_6.hello(
                            INSTANCE,
                            DEVICE,
                            false,
                            false,
                            true);
            try {
                java.util.Map<String, String> data =
                        IosCompanionProfile26_6.idsPrivateDeviceData(
                                DEVICE.toString());
                assertEquals(
                        DEVICE.toString()
                                .toUpperCase(
                                        java.util.Locale.ROOT),
                        data.get("u"));
                assertEquals(
                        hello.deviceUniqueId,
                        UUID.fromString(
                                data.get("u")));
                assertEquals(
                        13,
                        data.size());
                assertThrows(
                        IllegalArgumentException.class,
                        () -> IosCompanionProfile26_6.idsPrivateDeviceData(
                                null));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> IosCompanionProfile26_6.idsPrivateDeviceData(
                                "not-a-uuid"));
            } finally {
                hello.destroy();
            }
        }

    // --- PhonePropertySnapshot26_6Test ---

    @Test
        public void allWireNamesMatchTheExtractedFirmwareStrings() throws Exception {
            // Fixture resolved from the NSString pointers loaded for all 60
            // initializeGetters keys in 23G71, independently of this schema.
            try (java.io.InputStream input = getClass().getResourceAsStream(
                    "/nanoregistry/phone-property-names-23G71.txt")) {
                org.junit.Assert.assertNotNull(input);
                java.util.List<String> nativeNames = new String(input.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8).lines().toList();
                assertEquals(nativeNames, PhonePropertySnapshot26_6.PROPERTY_NAMES);
                assertTrue(nativeNames.contains("buildString"));
                assertTrue(nativeNames.contains("_supportedPairingStrategy"));
                assertTrue(nativeNames.contains("capabilities"));
                org.junit.Assert.assertFalse(nativeNames.contains("ProductType"));
            }
        }

    @Test
        public void schemaContainsExactPhoneSideCountAndBoundaryNames() {
            assertEquals(
                    60,
                    PhonePropertySnapshot26_6.PROPERTY_NAMES.size());
            assertEquals(
                    60,
                    PhonePropertySnapshot26_6.PROPERTY_NAMES
                            .stream()
                            .distinct()
                            .count());
            assertEquals(
                    "backgroundAtrialFibrillationVersion",
                    PhonePropertySnapshot26_6.PROPERTY_NAMES.get(
                            0));
            assertEquals(
                    "MDMManagementState",
                    PhonePropertySnapshot26_6.PROPERTY_NAMES.get(
                            59));
        }

    @Test
        public void fullSnapshotPreservesAllSlotsButOnlyExplicitValues() {
            NanoRegistryPropertyCodec.PropertiesChanged snapshot =
                    PhonePropertySnapshot26_6.fullSnapshot(
                            Map.of(
                                    "productType",
                                    NanoRegistryPropertyCodec
                                            .PropertyValue
                                            .string(
                                                    "iPhone18,1")),
                            123.5);
            byte[] encoded =
                    NanoRegistryPropertyCodec.encode(
                            snapshot);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertTrue(
                        decoded.thisIsAllOfThem);
                assertEquals(
                        Double.valueOf(
                                123.5),
                        decoded.bornOn);
                assertEquals(
                        60,
                        decoded.properties.size());
                assertEquals(
                        "productType",
                        decoded.properties.get(
                                20).name);
                assertEquals(
                        "iPhone18,1",
                        decoded.properties.get(
                                20).value.stringValue);
                assertNull(
                        decoded.properties.get(
                                19).value);
                assertNull(
                        decoded.properties.get(
                                21).value);
            } finally {
                snapshot.destroy();
                decoded.destroy();
                java.util.Arrays.fill(
                        encoded,
                        (byte) 0);
            }
        }

    @Test
        public void emptyUnknownAndNonFiniteProfilesFailBeforeEncoding() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PhonePropertySnapshot26_6.fullSnapshot(
                            Map.of(),
                            1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PhonePropertySnapshot26_6.fullSnapshot(
                            Map.of(
                                    "InventedProperty",
                                    NanoRegistryPropertyCodec
                                            .PropertyValue
                                            .string(
                                                    "x")),
                            1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PhonePropertySnapshot26_6.fullSnapshot(
                            Map.of(
                                    "productType",
                                    NanoRegistryPropertyCodec
                                            .PropertyValue
                                            .string(
                                                    "iPhone18,1")),
                            Double.NaN));
        }

    @Test
        public void unixEpochConversionMatchesAppleReferenceEpoch() {
            assertEquals(
                    0,
                    PhonePropertySnapshot26_6
                            .bornOnFromUnixMilliseconds(
                                    978_307_200_000L),
                    0);
            assertEquals(
                    1.25,
                    PhonePropertySnapshot26_6
                            .bornOnFromUnixMilliseconds(
                                    978_307_201_250L),
                    0);
        }
}
