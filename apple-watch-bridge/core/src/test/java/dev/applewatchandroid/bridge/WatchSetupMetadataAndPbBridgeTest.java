package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public final class WatchSetupMetadataAndPbBridgeTest {

    // --- WatchSetupMetadataCodecTest ---

    @Test
        public void discoveryIsModelIndependentAndSeparateFromVersionCompatibility() {
            var identifier = WatchSetupMetadataCodec.decodeIdentifier(
                    WatchSetupMetadataCodec.encodeIdentifier(4, 26943, 19, 14));
            for (int[] model : new int[][]{{6, 18}, {7, 5}, {7, 1}, {99, 1}}) {
                for (int version : new int[]{24, 25, 26, 27}) {
                    var metadata = WatchSetupMetadataCodec.decodeExtendedMetadata(
                            WatchSetupMetadataCodec.encodeExtendedMetadata(
                                    version, model[0], model[1], false, 0x001a0200L, null));
                    assertTrue(WatchSetupMetadataCodec.isNetworkRelayAdvertisement(identifier, metadata));
                    assertEquals(version >= 25 && version <= 26,
                            WatchSetupMetadataCodec.isNetworkRelayCandidate(identifier, metadata, 25, 26));
                }
            }
            var unknownProduct = WatchSetupMetadataCodec.decodeExtendedMetadata(
                    WatchSetupMetadataCodec.encodeExtendedMetadata(25, 0, 1, false, 0x001a0200L, null));
            assertFalse(WatchSetupMetadataCodec.isNetworkRelayAdvertisement(identifier, unknownProduct));
            var unsupportedStrategy = WatchSetupMetadataCodec.decodeIdentifier(
                    WatchSetupMetadataCodec.encodeIdentifier(3, 26943, 19, 14));
            assertFalse(WatchSetupMetadataCodec.isNetworkRelayAdvertisement(unsupportedStrategy, physicalMetadata()));
        }

    private static WatchSetupMetadataCodec.ExtendedMetadata physicalMetadata() {
            return WatchSetupMetadataCodec.decodeExtendedMetadata(BridgeTestBytes.hex("64 38 50 00 d0 10 00"));
        }

    @Test
        public void decodesPhysicalUltra2FixtureBitExactly() {
            WatchSetupMetadataCodec.Identifier identifier =
                    WatchSetupMetadataCodec.decodeIdentifier(
                            BridgeTestBytes.hex(
                                    "86 93 f4 ce"));
            WatchSetupMetadataCodec.ExtendedMetadata metadata =
                    WatchSetupMetadataCodec.decodeExtendedMetadata(
                            BridgeTestBytes.hex(
                                    "64 38 50 00 d0 10 00"));

            assertEquals(
                    4,
                    identifier.pairingStrategy);
            assertEquals(
                    26943,
                    identifier.advertisingIdentifier);
            assertEquals(
                    19,
                    identifier.deviceSize);
            assertEquals(
                    14,
                    identifier.enclosureMaterial);
            assertEquals(
                    "26943",
                    identifier.advertisingCode());
            assertEquals(
                    "26943EOT",
                    identifier.humanReadablePayload());

            assertEquals(
                    25,
                    metadata.pairingVersion);
            assertEquals(
                    7,
                    metadata.productVersionMajor);
            assertEquals(
                    5,
                    metadata.productVersionMinor);
            assertFalse(
                    metadata.postFailsafeObliteration);
            assertEquals(
                    0x001a_0200L,
                    metadata.encodedSystemVersion);
            assertEquals(
                    26,
                    metadata.systemVersionMajor());
            assertEquals(
                    2,
                    metadata.systemVersionMinor());
            assertEquals(
                    0,
                    metadata.systemVersionPatch());
            assertEquals(
                    "26.2.0",
                    metadata.systemVersionString());
            assertTrue(
                    metadata.hasCanonicalPadding);
            assertEquals(
                    "Watch7,5",
                    metadata.productType());
            assertTrue(
                    WatchSetupMetadataCodec
                            .isNetworkRelayCandidate(
                                    identifier,
                                    metadata,
                                    25,
                                    26));
        }

    @Test
        public void independentPackersReproducePhysicalFixture() {
            assertArrayEquals(
                    BridgeTestBytes.hex(
                            "86 93 f4 ce"),
                    WatchSetupMetadataCodec.encodeIdentifier(
                            4,
                            26943,
                            19,
                            14));
            assertArrayEquals(
                    BridgeTestBytes.hex(
                            "64 38 50 00 d0 10 00"),
                    WatchSetupMetadataCodec
                            .encodeExtendedMetadata(
                                    25,
                                    7,
                                    5,
                                    false,
                                    0x001a_0200L,
                                    null));
        }

    @Test
        public void metadataParserPreservesFutureTrailingExtension() {
            byte[] packed =
                    WatchSetupMetadataCodec
                            .encodeExtendedMetadata(
                                    26,
                                    7,
                                    5,
                                    true,
                                    0x001a_0600L,
                                    BridgeTestBytes.hex(
                                            "aa bb cc"));
            WatchSetupMetadataCodec.ExtendedMetadata decoded =
                    WatchSetupMetadataCodec
                            .decodeExtendedMetadata(
                                    packed);

            assertEquals(
                    26,
                    decoded.pairingVersion);
            assertTrue(
                    decoded.postFailsafeObliteration);
            assertEquals(
                    0x001a_0600L,
                    decoded.encodedSystemVersion);
            assertEquals(
                    "26.6.0",
                    decoded.systemVersionString());
            assertArrayEquals(
                    BridgeTestBytes.hex(
                            "aa bb cc"),
                    decoded.trailingExtension());
            assertArrayEquals(
                    packed,
                    decoded.packed());
        }

    @Test
        public void targetSelectionDoesNotDependOnOneIdentifier() {
            byte[] changedIdentifier =
                    WatchSetupMetadataCodec
                            .encodeIdentifier(
                                    4,
                                    51080,
                                    19,
                                    14);
            WatchSetupMetadataCodec.Identifier identifier =
                    WatchSetupMetadataCodec
                            .decodeIdentifier(
                                    changedIdentifier);
            WatchSetupMetadataCodec.ExtendedMetadata metadata =
                    WatchSetupMetadataCodec
                            .decodeExtendedMetadata(
                                    BridgeTestBytes.hex(
                                            "64 38 50 00 d0 10 00"));

            assertEquals(
                    "51080",
                    identifier.advertisingCode());
            assertTrue(
                    WatchSetupMetadataCodec
                            .isNetworkRelayCandidate(
                                    identifier,
                                    metadata,
                                    25,
                                    26));
        }

    @Test
        public void rejectsTruncatedAndOutOfWidthInputs() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> WatchSetupMetadataCodec
                            .decodeIdentifier(
                                    new byte[3]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> WatchSetupMetadataCodec
                            .decodeExtendedMetadata(
                                    new byte[6]));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> WatchSetupMetadataCodec
                            .encodeIdentifier(
                                    8,
                                    1,
                                    1,
                                    1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> WatchSetupMetadataCodec
                            .encodeExtendedMetadata(
                                    64,
                                    7,
                                    5,
                                    false,
                                    0,
                                    null));
        }

    // --- WatchSetupTargetSelectorTest ---

    @Test
        public void completeSetupAdvertisementsSelectAllModelsWithoutVersionFiltering() {
            for (int[] model : new int[][]{{6, 18}, {7, 5}, {7, 1}, {99, 1}}) {
                for (int version : new int[]{24, 25, 26, 27}) {
                    byte[] data = report(0, 1, true).data.clone();
                    byte[] metadata = WatchSetupMetadataCodec.encodeExtendedMetadata(
                            version, model[0], model[1], false, 0x001a0200L, null);
                    System.arraycopy(metadata, 0, data, 10, metadata.length);
                    var decoded = new HciCodec.AdvertisingReport(0, 1, new byte[6], -40, data,
                            HciCodec.parseWatchSetupPayload(data));
                    assertSame(decoded, new WatchSetupTargetSelector().accept(decoded, 0));
                    assertEquals("Watch" + model[0] + "," + model[1], decoded.setup.decodedMetadata.productType());
                }
            }
        }

    private static HciCodec.AdvertisingReport report(int type, int peer, boolean setup) {
            byte[] data = setup ? new byte[]{0x10,0x16,0x25,(byte)0xfe,0x06,
                    0x20,(byte)0x86,(byte)0x93,(byte)0xf4,(byte)0xce,0x64,0x38,0x50,0,(byte)0xd0,0x10,0}
                    : new byte[]{4,(byte)0xff,0x4c,0,0x10};
            return new HciCodec.AdvertisingReport(type,1,new byte[]{(byte)peer,2,3,4,5,6},-40,data,
                    HciCodec.parseWatchSetupPayload(data));
        }

    @Test
        public void genericAppleBeaconsCannotBecomeSyntheticPinSetupData() {
            var selector = new WatchSetupTargetSelector();
            assertNull(selector.accept(report(0,1,false), 0));
            var valid = report(0,1,true);
            var shortData = new HciCodec.WatchSetupPayload(new byte[]{0x20,0,0,0,0},1,
                    valid.setup.candidateIdentifier, valid.setup.metadata,
                    valid.setup.decodedIdentifier, valid.setup.decodedMetadata);
            assertNull(selector.accept(new HciCodec.AdvertisingReport(0,1,valid.address,-20,
                    valid.data,shortData), 100));
            assertSame(valid, selector.accept(valid, 200));
        }

    @Test
        public void scanResponseNeedsRecentConnectabilityFromTheSameAddress() {
            var selector = new WatchSetupTargetSelector();
            assertNull(selector.accept(report(4,1,true), 0));
            assertNull(selector.accept(report(0,1,false), 10));
            assertNull(selector.accept(report(4,2,true), 20));
            var scanResponse = report(4,1,true);
            var selected = selector.accept(scanResponse, 30);
            assertNotNull(selected);
            assertTrue(selected.isExpectedTarget());
            assertArrayEquals(scanResponse.setup.watchSetupData, selected.setup.watchSetupData);
            assertNull(selector.accept(scanResponse, 3000));
            assertNull(selector.accept(report(2,1,false), 3010));
            assertNull(selector.accept(scanResponse, 3020));
        }

    @Test
        public void activeScanRequestsResponsesUsingTheConfiguredIdentityType() {
            assertArrayEquals(new byte[]{1,0x60,0,0x60,0,1,0}, HciCodec.activeScanParameters(1));
            assertThrows(IllegalArgumentException.class, () -> HciCodec.activeScanParameters(3));
        }

    // --- PbBridgeCodecTest ---

    @Test
        public void buddyFinishedPushMatchesFirmwareWireVector() {
            var message = new PbBridgeCodec.PushBuddyFinished();
            assertEquals(3, message.protobufType());
            assertFalse(message.response());
            assertArrayEquals(BridgeTestBytes.hex("08 0a"), PbBridgeCodec.encode(message));
        }

    @Test
        public void activationFetchMatchesIndependentWireVector() {
            PbBridgeCodec.ActivationFetchRequest request =
                    new PbBridgeCodec.ActivationFetchRequest(
                            BridgeTestBytes.hex("01 02 03"));
            byte[] encoded =
                    PbBridgeCodec.encode(
                            request);
            PbBridgeCodec.ActivationFetchRequest decoded =
                    PbBridgeCodec.decodeActivationFetch(
                            encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("0a 03 01 02 03"),
                        encoded);
                assertArrayEquals(
                        BridgeTestBytes.hex("01 02 03"),
                        decoded.archivedRequest());
                assertEquals(
                        PbBridgeCodec.TYPE_PROXY_ACTIVATION,
                        request.protobufType());
                assertFalse(
                        request.response());
            } finally {
                request.destroy();
                decoded.destroy();
                wipe(encoded);
            }
        }

    @Test
        public void activationDataMatchesIndependentWireVector() {
            PbBridgeCodec.ActivationData transfer =
                    new PbBridgeCodec.ActivationData(
                            BridgeTestBytes.hex("de ad"),
                            BridgeTestBytes.hex("01 02 03"));
            byte[] encoded =
                    PbBridgeCodec.encode(
                            transfer);
            PbBridgeCodec.ActivationData decoded =
                    PbBridgeCodec.decodeActivationData(
                            encoded);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("0a 02 de ad 12 03 01 02 03"),
                        encoded);
                assertArrayEquals(
                        BridgeTestBytes.hex("de ad"),
                        decoded.activationData());
                assertArrayEquals(
                        BridgeTestBytes.hex("01 02 03"),
                        decoded.archivedResponseHeaders());
                assertFalse(
                        transfer.response());
            } finally {
                transfer.destroy();
                decoded.destroy();
                wipe(encoded);
            }
        }

    @Test
        public void activationOutcomeMessagesMatchWatchWireVectors() {
            PbBridgeCodec.ActivationSucceeded success =
                    new PbBridgeCodec.ActivationSucceeded();
            PbBridgeCodec.ActivationFailed failure =
                    new PbBridgeCodec.ActivationFailed(
                            "failed");
            byte[] successBytes =
                    PbBridgeCodec.encode(
                            success);
            byte[] failureBytes =
                    PbBridgeCodec.encode(
                            failure);
            PbBridgeCodec.ActivationFailed decoded =
                    PbBridgeCodec.decodeActivationFailed(
                            failureBytes);
            try {
                assertArrayEquals(
                        new byte[0],
                        successBytes);
                assertArrayEquals(
                        BridgeTestBytes.hex("0a 06 66 61 69 6c 65 64"),
                        failureBytes);
                assertEquals(
                        PbBridgeCodec.TYPE_ACTIVATION_SUCCEEDED,
                        success.protobufType());
                assertEquals(
                        PbBridgeCodec.TYPE_ACTIVATION_FAILED,
                        failure.protobufType());
                assertEquals(
                        "failed",
                        decoded.failureDescription());
                assertFalse(
                        success.response());
                assertFalse(
                        failure.response());
            } finally {
                wipe(successBytes);
                wipe(failureBytes);
            }
        }

    @Test
        public void beganActivatingEncodesEmptyAndValidatesEnvelope() {
            PbBridgeCodec.BeganActivating began =
                    new PbBridgeCodec.BeganActivating();
            byte[] encoded =
                    PbBridgeCodec.encode(
                            began);
            try {
                assertArrayEquals(
                        new byte[0],
                        encoded);
                assertEquals(
                        PbBridgeCodec.TYPE_BEGAN_ACTIVATING,
                        began.protobufType());
                assertFalse(
                        began.response());

                IdsSocketPairCodec.ProtobufMessage envelope =
                        PbBridgeCodec.envelope(
                                1,
                                1,
                                IdsSocketPairCodec.FLAG_HAS_TOPIC,
                                null,
                                "10000000-0000-4000-8000-000000000001",
                                PbBridgeCodec.SERVICE,
                                began,
                                null);
                try {
                    PbBridgeCodec.validateEnvelope(
                            envelope);
                } finally {
                    envelope.destroy();
                }
            } finally {
                wipe(encoded);
            }
        }

    @Test
        public void languageStatusUsesDoubleFixed64AndDistinguishesRelaunch() {
            PbBridgeCodec.LanguageAndLocaleStatus withoutRelaunch =
                    new PbBridgeCodec.LanguageAndLocaleStatus(
                            1);
            PbBridgeCodec.LanguageAndLocaleStatus afterRelaunch =
                    new PbBridgeCodec.LanguageAndLocaleStatus(
                            2);
            PbBridgeCodec.LanguageAndLocaleStatus unknown =
                    new PbBridgeCodec.LanguageAndLocaleStatus(
                            3);
            byte[] withoutRelaunchBytes =
                    PbBridgeCodec.encode(
                            withoutRelaunch);
            byte[] afterRelaunchBytes =
                    PbBridgeCodec.encode(
                            afterRelaunch);
            PbBridgeCodec.LanguageAndLocaleStatus decodedWithoutRelaunch =
                    PbBridgeCodec.decodeLanguageAndLocaleStatus(
                            withoutRelaunchBytes);
            PbBridgeCodec.LanguageAndLocaleStatus decodedAfterRelaunch =
                    PbBridgeCodec.decodeLanguageAndLocaleStatus(
                            afterRelaunchBytes);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("09 00 00 00 00 00 00 f0 3f"),
                        withoutRelaunchBytes);
                assertArrayEquals(
                        BridgeTestBytes.hex("09 00 00 00 00 00 00 00 40"),
                        afterRelaunchBytes);
                assertEquals(
                        1,
                        decodedWithoutRelaunch.status());
                assertEquals(
                        2,
                        decodedAfterRelaunch.status());
                assertTrue(
                        decodedWithoutRelaunch.completedWithoutRelaunch());
                assertFalse(
                        decodedWithoutRelaunch.completedAfterRelaunch());
                assertTrue(
                        decodedWithoutRelaunch.recognizedCompletion());
                assertFalse(
                        decodedAfterRelaunch.completedWithoutRelaunch());
                assertTrue(
                        decodedAfterRelaunch.completedAfterRelaunch());
                assertTrue(
                        decodedAfterRelaunch.recognizedCompletion());
                assertFalse(
                        unknown.recognizedCompletion());
                assertFalse(
                        withoutRelaunch.response());
                assertFalse(
                        afterRelaunch.response());
            } finally {
                wipe(withoutRelaunchBytes);
                wipe(afterRelaunchBytes);
            }
        }

    @Test
        public void languageLocaleAndTimezoneMatchIndependentWireVectors() {
            byte[] preferences =
                    LocalePreferencesArchiveCodec.encodeSetupPreferences(
                            List.of(
                                    "en-US",
                                    "uk-UA"),
                            "uk_UA");
            PbBridgeCodec.LanguageAndLocale settings =
                    new PbBridgeCodec.LanguageAndLocale(
                            List.of(
                                    "en-US",
                                    "uk-UA"),
                            "uk_UA",
                            preferences);
            PbBridgeCodec.ComputedTimeZone timeZone =
                    new PbBridgeCodec.ComputedTimeZone(
                            "Europe/Kyiv");
            byte[] settingsBytes =
                    PbBridgeCodec.encode(
                            settings);
            byte[] timeZoneBytes =
                    PbBridgeCodec.encode(
                            timeZone);
            PbBridgeCodec.LanguageAndLocale decodedSettings =
                    PbBridgeCodec.decodeLanguageAndLocale(
                            settingsBytes);
            PbBridgeCodec.ComputedTimeZone decodedTimeZone =
                    PbBridgeCodec.decodeComputedTimeZone(
                            timeZoneBytes);
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("0a 05 65 6e 2d 55 53 "
                                + "0a 05 75 6b 2d 55 41 "
                                + "12 05 75 6b 5f 55 41"),
                        Arrays.copyOf(
                                settingsBytes,
                                21));
                assertEquals(
                        0x1a,
                        settingsBytes[21] & 0xff);
                assertArrayEquals(
                        BridgeTestBytes.hex("0a 0b 45 75 72 6f 70 65 2f 4b 79 69 76"),
                        timeZoneBytes);
                assertEquals(
                        List.of(
                                "en-US",
                                "uk-UA"),
                        decodedSettings.appleLanguages());
                assertEquals(
                        "uk_UA",
                        decodedSettings.appleLocale());
                assertArrayEquals(
                        preferences,
                        decodedSettings.archivedPreferences());
                assertEquals(
                        "Europe/Kyiv",
                        decodedTimeZone.computedTimeZone());
            } finally {
                settings.destroy();
                decodedSettings.destroy();
                wipe(preferences);
                wipe(settingsBytes);
                wipe(timeZoneBytes);
            }
        }

    @Test
        public void newSetupMessagesRejectWrongWireShapes() {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeLanguageAndLocaleStatus(
                            BridgeTestBytes.hex("08 01")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeLanguageAndLocaleStatus(
                            BridgeTestBytes.hex("09 00 00 00 00 00 00 f8 7f")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeLanguageAndLocale(
                            BridgeTestBytes.hex("0a 02 65 6e 12 05 65 6e 5f 55 53")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeComputedTimeZone(
                            BridgeTestBytes.hex("0a 01 ff")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeComputedTimeZone(
                            BridgeTestBytes.hex("0a 03 55 54 43 0a 03 47 4d 54")));
        }

    @Test
        public void setupControlMessagesAreExactEmptyProtobufs() {
            PbBridgeCodec.ApplicationMessage[] messages = {
                    new PbBridgeCodec.ActivationSucceeded(),
                    new PbBridgeCodec.CanBeginActivation(),
                    new PbBridgeCodec.PrepareInitialSync(),
                    new PbBridgeCodec.PrepareInitialSyncResponse(),
                    new PbBridgeCodec.UpdateNanoRegistryNormal()
            };
            int[] expectedTypes = {
                    4,
                    11,
                    21,
                    18,
                    36
            };

            for (int index = 0;
                    index < messages.length;
                    index++) {
                byte[] encoded =
                        PbBridgeCodec.encode(
                                messages[index]);
                try {
                    assertArrayEquals(
                            new byte[0],
                            encoded);
                    assertEquals(
                            expectedTypes[index],
                            messages[index].protobufType());
                } finally {
                    wipe(encoded);
                }
            }
            assertTrue(
                    messages[3].response());
        }

    @Test
        public void envelopeValidationKeepsTypeTwoRolesAndResponseBitExact() {
            byte[] fetch =
                    BridgeTestBytes.hex("0a 01 7f");
            byte[] activation =
                    BridgeTestBytes.hex("0a 01 7f 12 01 01");
            IdsSocketPairCodec.ProtobufMessage fetchEnvelope =
                    envelope(
                            PbBridgeCodec.TYPE_PROXY_ACTIVATION,
                            false,
                            fetch);
            IdsSocketPairCodec.ProtobufMessage activationEnvelope =
                    envelope(
                            PbBridgeCodec.TYPE_PROXY_ACTIVATION,
                            false,
                            activation);
            IdsSocketPairCodec.ProtobufMessage responseEnvelope =
                    envelope(
                            PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC_RESPONSE,
                            true,
                            new byte[0]);
            try {
                PbBridgeCodec.validateEnvelope(
                        fetchEnvelope);
                PbBridgeCodec.validateEnvelope(
                        activationEnvelope);
                PbBridgeCodec.validateEnvelope(
                        responseEnvelope);
            } finally {
                fetchEnvelope.destroy();
                activationEnvelope.destroy();
                responseEnvelope.destroy();
                wipe(fetch);
                wipe(activation);
            }

            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        IdsSocketPairCodec.ProtobufMessage invalid =
                                envelope(
                                        PbBridgeCodec
                                                .TYPE_PREPARE_INITIAL_SYNC_RESPONSE,
                                        false,
                                        new byte[0]);
                        try {
                            PbBridgeCodec.validateEnvelope(
                                    invalid);
                        } finally {
                            invalid.destroy();
                        }
                    });
            assertThrows(
                    IllegalArgumentException.class,
                    () -> {
                        IdsSocketPairCodec.ProtobufMessage invalid =
                                envelope(
                                        PbBridgeCodec.TYPE_PREPARE_INITIAL_SYNC,
                                        false,
                                        new byte[0]);
                        try {
                            PbBridgeCodec.validateEnvelope(
                                    invalid);
                        } finally {
                            invalid.destroy();
                        }
                    });
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeActivationFetch(
                            BridgeTestBytes.hex("0a 01 01 12 01 02")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeActivationData(
                            BridgeTestBytes.hex("0a 01 01")));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> PbBridgeCodec.decodeActivationFetch(
                            BridgeTestBytes.hex("0a 01 01 0a 01 02")));
        }

    @Test
        public void activationFetchToleratesGroupsAndTrailingData() {
            // Field 1: bytes "01 02 03" (tag 0a, len 03), followed by Field 3 START_GROUP (tag 1b),
            // nested varint field 1 (tag 08, val 01), and Field 3 END_GROUP (tag 1c).
            byte[] withGroup = BridgeTestBytes.hex("0a 03 01 02 03 1b 08 01 1c");
            PbBridgeCodec.ActivationFetchRequest req =
                    PbBridgeCodec.decodeActivationFetch(withGroup);
            try {
                assertArrayEquals(BridgeTestBytes.hex("01 02 03"), req.archivedRequest());
            } finally {
                req.destroy();
            }

            // Field 1 followed by trailing non-tag or unexpected wire type
            byte[] withTrailing = BridgeTestBytes.hex("0a 03 01 02 03 1f 00");
            PbBridgeCodec.ActivationFetchRequest req2 =
                    PbBridgeCodec.decodeActivationFetch(withTrailing);
            try {
                assertArrayEquals(BridgeTestBytes.hex("01 02 03"), req2.archivedRequest());
            } finally {
                req2.destroy();
            }
        }

    @Test
        public void activationFetchDecompressesGzipPayload() throws Exception {
            byte[] uncompressed = BridgeTestBytes.hex("0a 03 01 02 03");
            java.io.ByteArrayOutputStream gzipOut = new java.io.ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(gzipOut)) {
                gzip.write(uncompressed);
            }
            byte[] compressed = gzipOut.toByteArray();

            PbBridgeCodec.ActivationFetchRequest req =
                    PbBridgeCodec.decodeActivationFetch(compressed);
            try {
                assertArrayEquals(BridgeTestBytes.hex("01 02 03"), req.archivedRequest());
            } finally {
                req.destroy();
                wipe(compressed);
            }
        }

    private static IdsSocketPairCodec.ProtobufMessage envelope(
                int protobufType,
                boolean response,
                byte[] payload) {
            return new IdsSocketPairCodec.ProtobufMessage(
                    1,
                    2,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    response
                            ? "20000000-0000-4000-8000-000000000002"
                            : null,
                    "10000000-0000-4000-8000-000000000001",
                    PbBridgeCodec.SERVICE,
                    protobufType,
                    response,
                    payload,
                    null);
        }

    private static void wipe(
                byte[] value) {
            if (value != null) {
                Arrays.fill(
                        value,
                        (byte) 0);
            }
        }
}
