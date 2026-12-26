package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import dev.applewatchandroid.bridge.discovery.CompositeDiscoveryEngine;
import dev.applewatchandroid.bridge.spi.AuthStyle;
import dev.applewatchandroid.bridge.spi.DiscoveredWatch;
import dev.applewatchandroid.bridge.spi.DiscoveryEventCodec;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import dev.applewatchandroid.bridge.spi.WatchAdvertisedProfile;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

public final class WatchDiscoveryTest {

    // --- CompositeDiscoveryEngineTest ---

    @Test
        public void productionDefaultIgnoresLegacyStrategiesAndMatchesStrategy4() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.PRODUCTION_DEFAULT);
            assertEquals(List.of(PairingStrategyId.NETWORK_RELAY_S4), engine.enabledMatcherStrategies());

            HciCodec.AdvertisingReport legacyS1 = report(new byte[]{1, 2, 3, 4, 5, 0x41}, -42,
                    nameAd("12345BAA"));
            assertNull(engine.accept(legacyS1, 100));
            assertTrue(engine.pollReady(10_000).isEmpty());

            HciCodec.AdvertisingReport modernS4 = modernS4Report(new byte[]{9, 8, 7, 6, 5, 0x42}, -55);
            try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> matched = engine.accept(modernS4, 200)) {
                assertNotNull(matched);
                assertEquals(PairingStrategyId.NETWORK_RELAY_S4, matched.strategyId);
                assertFalse(matched.strategyInferred);
            }
        }

    @Test
        public void explicitLegacyStrategiesRouteToExactStrategyMatcher() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);

            try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s1 =
                         engine.accept(report(new byte[]{1, 1, 1, 1, 1, 0x41}, -50, nameAd("11111BAA")), 100);
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s2 =
                         engine.accept(report(new byte[]{2, 2, 2, 2, 2, 0x42}, -50, nameAd("22222CAA")), 100);
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3 =
                         engine.accept(report(new byte[]{3, 3, 3, 3, 3, 0x43}, -50, nameAd("33333DAA")), 100)) {
                assertNotNull(s1);
                assertEquals(PairingStrategyId.SIMULTANEOUS_S1, s1.strategyId);
                assertFalse(s1.strategyInferred);

                assertNotNull(s2);
                assertEquals(PairingStrategyId.SEQUENTIAL_S2, s2.strategyId);
                assertFalse(s2.strategyInferred);

                assertNotNull(s3);
                assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, s3.strategyId);
                assertFalse(s3.strategyInferred);
            }
        }

    @Test
        public void unknownLegacyStrategyRoutesToPreferredEnabledLegacyStrategyNotHardcodedS3() {
            // Explicit S4 + S1 policy: an "Apple Watch 54321" ad without strategy char must buffer
            // and infer S1 after the hold window, not S3.
            StrategyPolicy policyS4S1 = StrategyPolicy.parseCsv("4,1");
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(policyS4S1);
            try {
                // Explicit S3 advertisement must be ignored when only S4 and S1 are enabled.
                assertNull(engine.accept(report(new byte[]{3, 3, 3, 3, 3, 0x43}, -45, nameAd("33333DAA")), 100));

                // Ambiguous "Apple Watch 54321" ad is buffered until hold expiry, then matches S1 as inferred.
                assertNull(engine.accept(report(new byte[]{4, 4, 4, 4, 4, 0x44}, -48, nameAd("Apple Watch 54321")), 100));
                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> tooEarly = engine.pollReady(1299);
                try {
                    assertTrue(tooEarly.isEmpty());
                } finally {
                    closeAll(tooEarly);
                }
                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> ready = engine.pollReady(1300);
                try {
                    assertEquals(1, ready.size());
                    WatchAdvertisedProfile<HciCodec.AdvertisingReport> inferred = ready.get(0);
                    assertEquals(PairingStrategyId.SIMULTANEOUS_S1, inferred.strategyId);
                    assertTrue(inferred.strategyInferred);
                    assertEquals(54321, inferred.advertisingIdentifier);
                } finally {
                    closeAll(ready);
                }
            } finally {
                engine.reset();
            }
        }

    @Test
        public void selectionTokenEnforcesFreshnessTtlAndWipesOnReset() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            WatchAdvertisedProfile<HciCodec.AdvertisingReport> s2 =
                    engine.accept(report(new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x60}, -51, nameAd("98765CAA")), 1000);
            assertNotNull(s2);

            String token = engine.observeSelection(s2, 1000);
            assertSame(s2, engine.select(token, 5999));
            assertNull(engine.select(token, 6001));

            engine.reset();
            assertArrayEquals(new byte[6], s2.addressCopy());
        }

    @Test
        public void opticalMatchingSynthesizes8CharNameFromFe25IdentifierWhenLocalNameAbsent() {
            byte[] id3 = WatchSetupMetadataCodec.encodeIdentifier(3, 12345, 0, 0);
            byte[] fe25OnlyAd = buildFe25Ad(id3, new byte[7]);
            LegacyWatchPairingCodec.LegacyAdvertisement parsed =
                    LegacyWatchPairingCodec.parseAdvertisement(fe25OnlyAd, HciCodec.parseWatchSetupPayload(fe25OnlyAd));
            assertNotNull(parsed);
            assertEquals(3, parsed.strategy);

            // strategy=3 -> 'D', enclosureMaterial=0 -> 'A', deviceSize=0 -> 'A', id=12345 -> "12345DAA"
            try (LegacyWatchPairingCodec.LegacyOpticalCode matching =
                         LegacyWatchPairingCodec.LegacyOpticalCode.parse(buildLegacyOpticalPayload("12345DAA"));
                 LegacyWatchPairingCodec.LegacyOpticalCode nonMatching =
                         LegacyWatchPairingCodec.LegacyOpticalCode.parse(buildLegacyOpticalPayload("99999DAA"))) {
                assertTrue(parsed.matchesOpticalCode(matching));
                assertFalse(parsed.matchesOpticalCode(nonMatching));
            }
        }

    @Test
        public void strategy4ScanRspAfterLegacyUuidAdvIndWinsWithoutLegacyS3Hijack() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            try {
                byte[] addr = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x61};
                assertNull(engine.accept(report(addr, -48, legacyUuidOnlyAd()), 100L));
                try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> matched =
                             engine.accept(modernS4ScanRspReport(addr, -47), 200L)) {
                    assertNotNull(matched);
                    assertEquals(PairingStrategyId.NETWORK_RELAY_S4, matched.strategyId);
                }
                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> ready = engine.pollReady(1500L);
                try {
                    assertTrue("Expected no deferred legacy S3 match after S4 SCAN_RSP", ready.isEmpty());
                } finally {
                    closeAll(ready);
                }
            } finally {
                engine.reset();
            }
        }

    @Test
        public void repeatedLegacyUuidAndDirectS3AdsSuppressedDuringS4TtlAndRecoverAfterExpiry() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            try {
                byte[] addr = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x62};
                assertNull(engine.accept(report(addr, -48, legacyUuidOnlyAd()), 100L));
                try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> matched =
                             engine.accept(modernS4ScanRspReport(addr, -47), 200L)) {
                    assertNotNull(matched);
                    assertEquals(PairingStrategyId.NETWORK_RELAY_S4, matched.strategyId);
                }

                assertNull(engine.accept(report(addr, -48, legacyUuidOnlyAd()), 300L));
                assertNull(engine.accept(report(addr, -48, nameAd("12345DAA")), 400L));
                assertNull(engine.accept(report(addr, -48, nameAd("Apple Watch 12345")), 450L));
                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> ready = engine.pollReady(1700L);
                try {
                    assertTrue("Repeated legacy UUID ADV_IND must stay suppressed within S4 TTL", ready.isEmpty());
                } finally {
                    closeAll(ready);
                }

                try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> afterExpiry =
                             engine.accept(report(addr, -48, nameAd("12345DAA")), 5_201L)) {
                    assertNotNull(afterExpiry);
                    assertEquals(PairingStrategyId.DIRECT_IPSEC_S3, afterExpiry.strategyId);
                    assertFalse(afterExpiry.strategyInferred);
                }
            } finally {
                engine.reset();
            }
        }

    @Test
        public void multiRpaWatchOs11PinScenarioSuppressesLegacyManualNameAcrossRpas() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            try {
                byte[] rpaA = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x64};
                byte[] rpaB = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x65};

                assertNull(engine.accept(report(rpaA, -48, nameAd("Apple Watch 12345")), 100L));
                try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4 =
                             engine.accept(modernS4Report(rpaB, -47), 500L)) {
                    assertNotNull(s4);
                    assertEquals(PairingStrategyId.NETWORK_RELAY_S4, s4.strategyId);
                    assertEquals(12345, s4.advertisingIdentifier);
                }

                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> ready = engine.pollReady(1500L);
                try {
                    assertTrue("RPA-A legacy manual-name candidate must be suppressed by RPA-B S4", ready.isEmpty());
                } finally {
                    closeAll(ready);
                }

                assertNull(engine.accept(report(rpaA, -48, nameAd("Apple Watch 12345")), 1600L));
                assertNull(engine.accept(report(rpaA, -48, nameAd("12345DAA")), 1700L));
                List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> later = engine.pollReady(2900L);
                try {
                    assertTrue("Subsequent legacy ads with same advId must stay suppressed", later.isEmpty());
                } finally {
                    closeAll(later);
                }
            } finally {
                engine.reset();
            }
        }

    @Test
        public void observeSelectionUpgradesS3ToS4AndRotatesS4AcrossRpasReusingTokenAndClosingOld() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            byte[] rpaA = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x66};
            byte[] rpaB = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x67};
            byte[] rpaC = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x68};
            try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3RpaA =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.DIRECT_IPSEC_S3,
                                 true,
                                 1,
                                 rpaA,
                                 -50,
                                 null,
                                 "Apple Watch (Legacy S3)",
                                 PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(),
                                 -1,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 null,
                                 report(rpaA, -50, nameAd("Apple Watch 12345")),
                                 12345);
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4RpaB =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.NETWORK_RELAY_S4,
                                 false,
                                 1,
                                 rpaB,
                                 -48,
                                 "Watch7,1",
                                 "Watch7,1",
                                 "11.6.2",
                                 24,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 new byte[12],
                                 modernS4Report(rpaB, -48),
                                 12345);
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4RpaC =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.NETWORK_RELAY_S4,
                                 false,
                                 1,
                                 rpaC,
                                 -46,
                                 "Watch7,1",
                                 "Watch7,1",
                                 "11.6.2",
                                 24,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 new byte[12],
                                 modernS4Report(rpaC, -46),
                                 12345)) {
                String token1 = engine.observeSelection(s3RpaA, 1000L);
                assertSame(s3RpaA, engine.select(token1, 1100L));

                // Multi-RPA S3 -> S4 upgrade reuses token1 and closes old S3 profile.
                String tokenAfterUpgrade = engine.observeSelection(s4RpaB, 1400L);
                assertEquals(token1, tokenAfterUpgrade);
                assertSame(s4RpaB, engine.select(token1, 1500L));
                assertArrayEquals(new byte[6], s3RpaA.addressCopy());

                // Multi-RPA S4 -> S4 rotation reuses token1 and closes old S4 profile.
                String tokenAfterRotate = engine.observeSelection(s4RpaC, 1800L);
                assertEquals(token1, tokenAfterRotate);
                assertSame(s4RpaC, engine.select(token1, 1900L));
                assertArrayEquals(new byte[6], s4RpaB.addressCopy());
                assertArrayEquals(rpaC, s4RpaC.addressCopy());
            } finally {
                engine.reset();
            }
        }

    @Test
        public void observeSelectionRejectsCrossRpaS4ToS3DowngradeWithoutClosingCallerProfile() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            byte[] rpaA = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x69};
            byte[] rpaB = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x6A};
            try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4 =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.NETWORK_RELAY_S4,
                                 false,
                                 1,
                                 rpaA,
                                 -48,
                                 "Watch7,1",
                                 "Watch7,1",
                                 "11.6.2",
                                 24,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 new byte[12],
                                 modernS4Report(rpaA, -48),
                                 12345);
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3 =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.DIRECT_IPSEC_S3,
                                 false,
                                 1,
                                 rpaB,
                                 -50,
                                 null,
                                 "Apple Watch (Legacy S3)",
                                 PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(),
                                 -1,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 null,
                                 report(rpaB, -50, nameAd("12345DAA")),
                                 12345)) {
                String token = engine.observeSelection(s4, 1000L);
                String afterS3 = engine.observeSelection(s3, 1400L);
                assertEquals(token, afterS3);
                assertSame(s4, engine.select(token, 1500L));
                assertArrayEquals(rpaB, s3.addressCopy());
                assertNull(engine.accept(report(rpaB, -50, nameAd("12345DAA")), 1600L));

                s3.close();
                assertArrayEquals(new byte[6], s3.addressCopy());
            } finally {
                engine.reset();
            }
        }

    @Test
        public void observeSelectionDoesNotDowngradeS4ToS3OrWipeCallerS3Profile() {
            CompositeDiscoveryEngine<HciCodec.AdvertisingReport, HciCodec.AdvertisingReport> engine =
                    WatchDiscoveryEngines.forPolicy(StrategyPolicy.ALL_WITH_EXPERIMENTAL);
            byte[] addr = new byte[]{0x10, 0x20, 0x30, 0x40, 0x50, 0x63};
            try (WatchAdvertisedProfile<HciCodec.AdvertisingReport> s4 =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.NETWORK_RELAY_S4,
                                 false,
                                 1,
                                 addr,
                                 -48,
                                 "Watch7,1",
                                 "Watch7,1",
                                 "11.2",
                                 25,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 new byte[12],
                                 modernS4Report(addr, -48));
                 WatchAdvertisedProfile<HciCodec.AdvertisingReport> s3 =
                         new WatchAdvertisedProfile<>(
                                 PairingStrategyId.DIRECT_IPSEC_S3,
                                 false,
                                 1,
                                 addr,
                                 -50,
                                 null,
                                 "Apple Watch (Legacy S3)",
                                 PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(),
                                 -1,
                                 Set.of(AuthStyle.PIN, AuthStyle.OPTICAL),
                                 null,
                                 report(addr, -50, nameAd("12345DAA")))) {
                String token = engine.observeSelection(s4, 1000L);
                String afterS3 = engine.observeSelection(s3, 1400L);
                assertEquals(token, afterS3);
                assertSame(s4, engine.select(token, 1500L));
                assertArrayEquals(addr, s3.addressCopy());
                assertNull(engine.accept(report(addr, -50, nameAd("12345DAA")), 1600L));

                s3.close();
                assertArrayEquals(new byte[6], s3.addressCopy());
            } finally {
                engine.reset();
            }
        }

    private static byte[] legacyUuidOnlyAd() {
            return new byte[]{
                    17, 0x06,
                    (byte) 0x96, (byte) 0xC1, (byte) 0x9F, (byte) 0x55,
                    0x31, (byte) 0xC9, 0x21, (byte) 0xB8,
                    (byte) 0xC3, 0x4C, 0x5C, (byte) 0xB2,
                    0x0F, 0x73, (byte) 0xA4, (byte) 0x9A
            };
        }

    private static HciCodec.AdvertisingReport modernS4ScanRspReport(byte[] addr, int rssi) {
            byte[] id = WatchSetupMetadataCodec.encodeIdentifier(4, 12345, 1, 0);
            byte[] meta = WatchSetupMetadataCodec.encodeExtendedMetadata(25, 7, 5, false, 0x001A0200L, new byte[0]);
            byte[] ad = buildFe25Ad(id, meta);
            return new HciCodec.AdvertisingReport(4, 1, addr, rssi, ad, HciCodec.parseWatchSetupPayload(ad));
        }

    private static void closeAll(List<WatchAdvertisedProfile<HciCodec.AdvertisingReport>> profiles) {
            for (WatchAdvertisedProfile<HciCodec.AdvertisingReport> profile : profiles) {
                if (profile != null) {
                    profile.close();
                }
            }
        }

    private static byte[] buildLegacyOpticalPayload(String advertisedName) {
            String text = "3--1--" + advertisedName + "--00112233445566778899AABBCCDDEEFF--0--0&&7.5";
            byte[] textBytes = text.getBytes(StandardCharsets.US_ASCII);
            byte[] opticalPayload = new byte[110];
            System.arraycopy(textBytes, 0, opticalPayload, 0, textBytes.length);
            return opticalPayload;
        }

    private static HciCodec.AdvertisingReport report(byte[] addr, int rssi, byte[] ad) {
            return new HciCodec.AdvertisingReport(0, 1, addr, rssi, ad, HciCodec.parseWatchSetupPayload(ad));
        }

    private static HciCodec.AdvertisingReport modernS4Report(byte[] addr, int rssi) {
            byte[] id = WatchSetupMetadataCodec.encodeIdentifier(4, 12345, 1, 0);
            byte[] meta = WatchSetupMetadataCodec.encodeExtendedMetadata(25, 7, 5, false, 0x001A0200L, new byte[0]);
            byte[] ad = buildFe25Ad(id, meta);
            return new HciCodec.AdvertisingReport(0, 1, addr, rssi, ad, HciCodec.parseWatchSetupPayload(ad));
        }

    private static byte[] nameAd(String name) {
            byte[] bytes = name.getBytes(StandardCharsets.US_ASCII);
            byte[] ad = new byte[2 + bytes.length];
            ad[0] = (byte) (bytes.length + 1);
            ad[1] = 0x09;
            System.arraycopy(bytes, 0, ad, 2, bytes.length);
            return ad;
        }

    private static byte[] buildFe25Ad(byte[] id, byte[] meta) {
            byte[] ad = new byte[10 + meta.length];
            ad[0] = (byte) (ad.length - 1);
            ad[1] = 0x16;
            ad[2] = 0x25;
            ad[3] = (byte) 0xFE;
            ad[4] = 0x06;
            ad[5] = 0x20;
            System.arraycopy(id, 0, ad, 6, 4);
            System.arraycopy(meta, 0, ad, 10, meta.length);
            return ad;
        }

    // --- DiscoveryEventCodecTest ---

    @Test
        public void roundTripV2ForStrategy4AndLegacyStrategies() {
            String token4 = UUID.randomUUID().toString();
            DiscoveredWatch s4 = new DiscoveredWatch(
                    token4, "Watch7,1", "Watch7,1", "11.2", -48,
                    PairingStrategyId.NETWORK_RELAY_S4, false, Set.of(AuthStyle.PIN, AuthStyle.OPTICAL));
            String encoded4 = DiscoveryEventCodec.encodeV2(s4);
            assertTrue(encoded4.startsWith(DiscoveryEventCodec.V2_PREFIX));

            String line = "[WatchHal] [T+00123ms|Δ0012ms] " + encoded4;
            String located = WatchDiscoveryEvent.findV2(line);
            assertEquals(encoded4, located);

            DiscoveredWatch decoded4 = DiscoveryEventCodec.decodeV2(located);
            assertEquals(token4, decoded4.token());
            assertEquals("Watch7,1", decoded4.productType());
            assertEquals("Watch7,1", decoded4.displayName());
            assertEquals("11.2", decoded4.watchOs());
            assertEquals(-48, decoded4.rssi());
            assertEquals(PairingStrategyId.NETWORK_RELAY_S4, decoded4.strategy());
            assertFalse(decoded4.experimental());
            assertTrue(decoded4.authStyles().contains(AuthStyle.PIN));
            assertTrue(decoded4.authStyles().contains(AuthStyle.OPTICAL));

            String token1 = UUID.randomUUID().toString();
            DiscoveredWatch s1 = new DiscoveredWatch(
                    token1, null, "Apple Watch (Legacy S1)", "watchOS 1-3", -61,
                    PairingStrategyId.SIMULTANEOUS_S1, true, Set.of(AuthStyle.PIN));
            DiscoveredWatch decoded1 = DiscoveryEventCodec.decodeV2(DiscoveryEventCodec.encodeV2(s1));
            assertNull(decoded1.productType());
            assertEquals("Apple Watch (Legacy S1)", decoded1.displayName());
            assertEquals(PairingStrategyId.SIMULTANEOUS_S1, decoded1.strategy());
            assertTrue(decoded1.experimental());
            assertEquals(Set.of(AuthStyle.PIN), decoded1.authStyles());
        }

    @Test
        public void encodeV2EmitsAsciiHyphenWatchOsRangesForLegacyStrategies() {
            assertEquals("watchOS 6-10", PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange());
            assertEquals("watchOS 1-3", PairingStrategyId.SIMULTANEOUS_S1.watchOsRange());
            assertEquals("watchOS 3-5", PairingStrategyId.SEQUENTIAL_S2.watchOsRange());

            DiscoveredWatch s3 = new DiscoveredWatch(
                    UUID.randomUUID().toString(), null, "Apple Watch (Legacy S3)",
                    PairingStrategyId.DIRECT_IPSEC_S3.watchOsRange(), -55,
                    PairingStrategyId.DIRECT_IPSEC_S3, true, Set.of(AuthStyle.PIN, AuthStyle.OOB_KEY));
            String encodedS3 = DiscoveryEventCodec.encodeV2(s3);
            assertTrue(encodedS3, encodedS3.contains("\"watchOs\":\"watchOS 6-10\""));
            assertFalse(encodedS3, encodedS3.contains("\u2013"));
            assertEquals("watchOS 6-10", DiscoveryEventCodec.decodeV2(encodedS3).watchOs());

            DiscoveredWatch s1 = new DiscoveredWatch(
                    UUID.randomUUID().toString(), null, "Apple Watch (Legacy S1)",
                    PairingStrategyId.SIMULTANEOUS_S1.watchOsRange(), -61,
                    PairingStrategyId.SIMULTANEOUS_S1, true, Set.of(AuthStyle.PIN));
            String encodedS1 = DiscoveryEventCodec.encodeV2(s1);
            assertTrue(encodedS1, encodedS1.contains("\"watchOs\":\"watchOS 1-3\""));
            assertFalse(encodedS1, encodedS1.contains("\u2013"));
            assertEquals("watchOS 1-3", DiscoveryEventCodec.decodeV2(encodedS1).watchOs());

            DiscoveredWatch s2 = new DiscoveredWatch(
                    UUID.randomUUID().toString(), null, "Apple Watch (Legacy S2)",
                    PairingStrategyId.SEQUENTIAL_S2.watchOsRange(), -60,
                    PairingStrategyId.SEQUENTIAL_S2, true, Set.of(AuthStyle.PIN));
            String encodedS2 = DiscoveryEventCodec.encodeV2(s2);
            assertTrue(encodedS2, encodedS2.contains("\"watchOs\":\"watchOS 3-5\""));
            assertFalse(encodedS2, encodedS2.contains("\u2013"));
            assertEquals("watchOS 3-5", DiscoveryEventCodec.decodeV2(encodedS2).watchOs());
        }

    @Test
        public void encodeV1MaintainsLegacy5FieldContract() {
            String token = UUID.randomUUID().toString();
            DiscoveredWatch s4 = new DiscoveredWatch(
                    token, "Watch6,10", "Watch6,10", "10.6", -53,
                    PairingStrategyId.NETWORK_RELAY_S4, false, Set.of(AuthStyle.PIN));
            String v1 = DiscoveryEventCodec.encodeV1(s4);
            assertEquals("WATCH_DISCOVERED_V1:" + token + ":Watch6,10:10.6:-53", v1);
            assertEquals(v1, WatchDiscoveryEvent.find("[WatchHal] " + v1));
        }

    @Test
        public void decodeV2RejectsOversizedUnknownFieldsAndInvalidValues() {
            String validToken = UUID.randomUUID().toString();
            assertThrows(IllegalArgumentException.class, () -> DiscoveryEventCodec.decodeV2(
                    "WATCH_DISCOVERED_V2:{\"token\":\"not-a-uuid\",\"displayName\":\"W\",\"rssi\":-50,\"strategy\":4,\"experimental\":false}"));
            assertThrows(IllegalArgumentException.class, () -> DiscoveryEventCodec.decodeV2(
                    "WATCH_DISCOVERED_V2:{\"token\":\"" + validToken + "\",\"displayName\":\"W\",\"rssi\":-50,\"strategy\":9,\"experimental\":false}"));
            assertThrows(IllegalArgumentException.class, () -> DiscoveryEventCodec.decodeV2(
                    "WATCH_DISCOVERED_V2:{\"token\":\"" + validToken + "\",\"displayName\":\"W\",\"rssi\":99,\"strategy\":4,\"experimental\":false}"));
            assertThrows(IllegalArgumentException.class, () -> DiscoveryEventCodec.decodeV2(
                    "WATCH_DISCOVERED_V2:{\"token\":\"" + validToken + "\",\"displayName\":\"W\",\"rssi\":-50,\"strategy\":4,\"extra\":1}"));
            String oversized = "WATCH_DISCOVERED_V2:{\"token\":\"" + validToken + "\",\"displayName\":\""
                    + "A".repeat(DiscoveryEventCodec.MAX_V2_JSON_LENGTH) + "\",\"rssi\":-50,\"strategy\":4}";
            assertNull(DiscoveryEventCodec.findV2(oversized));
            assertThrows(IllegalArgumentException.class, () -> DiscoveryEventCodec.decodeV2(oversized));
        }

    // --- WatchDiscoveryEventTest ---

    private static final String EVENT =
                "WATCH_DISCOVERED_V1:453e5743-08ed-42b7-8b18-8736444471ca:Watch6,10:26.6.0:-54";

    @Test public void findsEventBehindHelperLogPrefix() {
            assertEquals(EVENT, WatchDiscoveryEvent.find("[WatchHal] [T+18149ms|Δ1007ms] " + EVENT));
            assertEquals(5, WatchDiscoveryEvent.find("[WatchHal] [T+18149ms|Δ1007ms] " + EVENT).split(":").length);
        }

    @Test public void findsUnprefixedEvent() {
            assertEquals(EVENT, WatchDiscoveryEvent.find(EVENT));
        }

    @Test public void ignoresOtherLines() {
            assertNull(WatchDiscoveryEvent.find("[WatchHal] [T+00633ms|Δ0000ms] LE SCAN ACTIVE: FE25/subtype 06"));
            assertNull(WatchDiscoveryEvent.find("FOO_" + EVENT));
            assertNull(WatchDiscoveryEvent.find("[WatchHal] [T+00100ms|Δ0001ms] note about WATCH_DISCOVERED_V1: skipped"));
            assertNull(WatchDiscoveryEvent.find(EVENT + ":extra"));
            assertNull(WatchDiscoveryEvent.find(""));
            assertNull(WatchDiscoveryEvent.find(null));
        }

    // --- WatchDiscoverySelectionTest ---

    @Test public void refreshPreservesTokenAndSelectsLatestVerifiedReport() {
            var choices = new WatchDiscoverySelection<String>();
            String token = choices.observe("private address", "first report", 1);
            assertEquals(token, choices.observe("private address", "new report", 100));
            assertEquals("new report", choices.select(token, 200));
            assertFalse(token.contains("address"));
        }

    @Test public void staleUnknownAndFutureReportsCannotBeSelected() {
            var choices = new WatchDiscoverySelection<String>();
            String token = choices.observe("a", "peer", 100);
            assertNull(choices.select(token, 5_101));
            assertNull(choices.select(token, 99));
            assertNull(choices.select("unknown", 100));
        }

    @Test public void boundedInventoryAndSessionTokensPreventCrossSessionSelection() {
            var choices = new WatchDiscoverySelection<Integer>();
            String first = choices.observe("0", 0, 1);
            for (int index = 1; index <= 8; index++) choices.observe("" + index, index, 1);
            assertNull(choices.select(first, 1));
            var next = new WatchDiscoverySelection<Integer>();
            next.observe("0", 0, 1);
            assertNull(next.select(first, 1));
        }
}
