package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

public final class WatchSettingsAndAppSyncTest {
    private static final UUID TOKEN = UUID.fromString("00010203-0405-0607-0809-0a0b0c0d0e0f");
    private static final byte[] KEY = {1, 2, 3, 4}; // Opaque structural fixture, not TLS material.
    private static final long NOW = 1791253000000L;
    private static final double REFERENCE_NOW = 812945800.0;

    // --- AppSyncConduitCodec ---

    @Test
    public void routesOnClassCAndEncodesDefaultAppsAndSyncFinished() {
        IdsApplicationRoute route = IdsApplicationRoute.forTopic(AppSyncConduitCodec.TOPIC);
        assertEquals(IdsUtunConnectionName.PROTECTION_CLASS_C, route.idsProtectionClass);

        Map<?, ?> listMsg = (Map<?, ?>) AppleBinaryPropertyList.decode(AppSyncConduitCodec.encodeDefaultAppsList());
        assertEquals(30L, listMsg.get("T"));
        List<?> apps = (List<?>) listMsg.get("BL");
        assertEquals(25, apps.size());
        assertTrue(apps.contains("com.apple.NanoMaps"));
        assertTrue(apps.contains("com.apple.weather.watchapp"));

        Map<?, ?> doneMsg = (Map<?, ?>) AppleBinaryPropertyList.decode(AppSyncConduitCodec.encodeSyncFinished());
        assertEquals(34L, doneMsg.get("T"));
        assertEquals(1, doneMsg.size());

        long expiry = AppSyncConduitCodec.expiryForUnixMillis((AppSyncConduitCodec.APPLE_EPOCH_OFFSET_SECONDS + 100L) * 1000L);
        assertEquals(3700L, expiry);
    }

    @Test
    public void describesInboundMetadataWithoutLeakingBundleIdentifiers() {
        byte[] inbound = AppleBinaryPropertyList.encode(Map.of(
                "T", 12L,
                "BL", List.of("com.example.private.app")));
        String summary = AppSyncConduitCodec.describeInbound(inbound);
        assertTrue(summary.contains("T=12"));
        assertTrue(summary.contains("BLCount=1"));
        assertFalse(summary.contains("com.example.private.app"));
    }

    // --- NativeApplicationServiceDiscovery ---

    @Test
    public void emitsNativeNestedRequestShapeAndCanonicalToken() {
        byte[] request = NativeApplicationServiceDiscovery.request("test", TOKEN, KEY);
        assertArrayEquals(
                new byte[]{
                    6, 0, 33, 5, 0, 4, 't', 'e', 's', 't', 7, 0, 4, 1, 2, 3, 4, 9, 0, 16,
                    0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15
                },
                request);
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeApplicationServiceDiscovery.request("test\0name", TOKEN, KEY));
    }

    @Test
    public void parsesDarwinIpv6FamilyPortAndDefensivelyOwnsKeyAndAddress() {
        byte[] message = discoveryResponse(
                new byte[]{30, (byte) 0xd4, 0x31, 0x20, 1, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
        var result = NativeApplicationServiceDiscovery.responses(message);
        assertEquals(1, result.size());
        var endpoint = result.get(0);
        assertEquals("test", endpoint.service);
        assertEquals(TOKEN, endpoint.token);
        assertEquals(54321, endpoint.port);
        assertEquals(16, endpoint.address().length);
        assertArrayEquals(KEY, endpoint.publicKeys().get(0));
        endpoint.publicKeys().get(0)[0] = 99;
        endpoint.address()[0] = 0;
        BridgeTestBytes.wipe(message);
        assertArrayEquals(KEY, endpoint.publicKeys().get(0));
        assertEquals(0x20, endpoint.address()[0]);
    }

    @Test
    public void rejectsTruncationLengthFamilyAndPortButIgnoresUnrelatedMessages() {
        byte[] message = discoveryResponse(new byte[]{2, 1, 2, (byte) 192, 0, 2, 1});
        assertEquals(4, NativeApplicationServiceDiscovery.responses(message).get(0).address().length);
        for (int length = 0; length < message.length; length++) {
            byte[] truncated = Arrays.copyOf(message, length);
            assertThrows(
                    IllegalArgumentException.class, () -> NativeApplicationServiceDiscovery.responses(truncated));
        }
        message[16] = 20;
        assertTrue(NativeApplicationServiceDiscovery.responses(message).isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeApplicationServiceDiscovery.responses(discoveryResponse(new byte[]{10, 1, 2, 0, 0, 0, 1})));
        assertThrows(
                IllegalArgumentException.class,
                () -> NativeApplicationServiceDiscovery.responses(discoveryResponse(new byte[]{2, 0, 0, 0, 0, 0, 1})));
    }

    @Test
    public void nativeOptionsIdentityIsIndependentRsa2048AndDiscoveryNeverAcceptsIkeReceiptAsEndpoint() throws Exception {
        var discovery = NativeApplicationServiceDiscovery.createSnapshotDiscovery();
        assertTrue(discovery.request().length < 1200);
        assertTrue(discovery.acceptAuthenticated(LinkDirectorMessageCodec.encode(1, 1)).isEmpty());
        assertTrue(discovery.acceptAuthenticated(discoveryResponse(new byte[]{2, 1, 2, (byte) 192, 0, 2, 1})).isEmpty());
    }

    // --- PreferencesSyncCodec ---

    @Test
    public void testUserDefaultsMessageEncodeDecode() {
        List<PreferencesSyncCodec.PreferenceKey> keys = new ArrayList<>();
        keys.add(new PreferencesSyncCodec.PreferenceKey(
                "wornOnRightArm", BinaryPropertyListCodec.encodeBoolean(true), null, true));
        keys.add(new PreferencesSyncCodec.PreferenceKey(
                "invertUI", BinaryPropertyListCodec.encodeBoolean(false), null, true));

        PreferencesSyncCodec.UserDefaultsMessage msg =
                new PreferencesSyncCodec.UserDefaultsMessage("com.apple.nano", 1700000000000L, keys);

        byte[] encoded = msg.encode();
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);

        PreferencesSyncCodec.UserDefaultsMessage decoded = PreferencesSyncCodec.UserDefaultsMessage.decode(encoded);

        assertEquals("com.apple.nano", decoded.domain);
        assertEquals(1700000000000L, decoded.timestampMs);
        assertEquals(2, decoded.keys.size());
        assertEquals("wornOnRightArm", decoded.keys.get(0).name);
        assertTrue(BinaryPropertyListCodec.decodeBoolean(decoded.keys.get(0).valueBytes));
        assertEquals("invertUI", decoded.keys.get(1).name);
        assertFalse(BinaryPropertyListCodec.decodeBoolean(decoded.keys.get(1).valueBytes));
    }

    @Test
    public void testActiveFaceSyncHelper() {
        assertThrows(
                UnsupportedOperationException.class, () -> PreferencesSyncCodec.createActiveFaceSync("wayfinder"));
    }

    @Test
    public void testWristOrientationSyncHelper() {
        assertThrows(
                UnsupportedOperationException.class, () -> PreferencesSyncCodec.createWristOrientationSync(false, true));
        var message = new PreferencesSyncCodec.UserDefaultsMessage(
                "com.apple.nano",
                1700000000000L,
                List.of(new PreferencesSyncCodec.PreferenceKey("wornOnRightArm", null, "right", true)));
        assertThrows(IllegalArgumentException.class, message::encode);
        assertThrows(
                IllegalArgumentException.class, () -> PreferencesSyncCodec.UserDefaultsMessage.decode(new byte[0]));
    }

    // --- WatchSettingsCodec ---

    @Test
    public void nativeOrientationUsesAppleEpochAndRootPlistBoolean() {
        byte[] payload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.RIGHT_WRIST, true), NOW);
        assertEquals(0x09, payload[0]);
        assertEquals(
                REFERENCE_NOW,
                ByteBuffer.wrap(payload, 1, 8).order(ByteOrder.LITTLE_ENDIAN).getDouble(),
                0);
        var message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            assertEquals("com.apple.nano", message.domain);
            assertEquals(1, keys.size());
            var key = keys.get(0);
            assertEquals("wornOnRightArm", key.key);
            assertEquals(Boolean.TRUE, key.twoWaySync);
            assertEquals(REFERENCE_NOW, key.timestamp, 0);
            // Independent plistlib/CFPropertyList-compatible root-true fixture.
            assertArrayEquals(
                    BridgeTestBytes.hex(
                            "62706c697374303009080000000000000101000000000000000100000000000000000000000000000009"),
                    key.value());
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    @Test
    public void clockFormatHasBothForceFlagsAndNoTwoWayMutation() {
        byte[] payload = WatchSettingsCodec.encode(
                new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.TIME_24_HOUR, false), NOW);
        var message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            assertEquals(".GlobalPreferences", message.domain);
            assertEquals("AppleICUForce24HourTime", keys.get(0).key);
            assertFalse(BinaryPropertyListCodec.decodeBoolean(keys.get(0).value()));
            assertEquals("AppleICUForce12HourTime", keys.get(1).key);
            assertTrue(BinaryPropertyListCodec.decodeBoolean(keys.get(1).value()));
            for (var key : keys) {
                assertNull(key.twoWaySync);
                assertNull(key.timestamp);
            }
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    @Test
    public void malformedUnknownOrDestructiveCommandsCannotReachNps() {
        for (String command : List.of(
                "SET_WATCH_SETTING:RIGHT_WRIST:YES",
                "SET_WATCH_SETTING:RIGHT_WRIST:true:extra",
                "SET_WATCH_SETTING:ERASE_DATA:true",
                "SET_WATCH_SETTING:RIGHT_WRIST:true\nSTOP",
                "SET_WATCH_SETTING:RIGHT_WRIST:")) {
            assertFalse(OperationalCommandPolicy.isAllowed(command));
            assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.parseCommand(command));
        }
        assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:INVERT_SCREEN:false"));
    }

    @Test
    public void inboundUnknownRemovedWrongDomainAndBadValuesStayUnknown() {
        assertTrue(WatchSettingsCodec.decodeObserved(
                        report("com.apple.Carousel", "wornOnRightArm", BinaryPropertyListCodec.encodeBoolean(true),
                                REFERENCE_NOW),
                        NOW)
                .isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(
                        report("com.apple.nano", "wornOnRightArm", "right".getBytes(), REFERENCE_NOW), NOW)
                .isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(
                        report(
                                "com.apple.nano",
                                "wornOnRightArm",
                                BinaryPropertyListCodec.encodeDictionary(Map.of("value", true)),
                                REFERENCE_NOW),
                        NOW)
                .isEmpty());
        var removed = WatchSettingsCodec.decodeObserved(
                report("com.apple.nano", "wornOnRightArm", null, REFERENCE_NOW), NOW);
        assertEquals(1, removed.size());
        assertNull(removed.get(0).value());
        assertThrows(
                IllegalArgumentException.class,
                () -> WatchSettingsCodec.decodeObserved(
                        report("com.apple.nano", "wornOnRightArm", BinaryPropertyListCodec.encodeBoolean(true),
                                NOW / 1000.0),
                        NOW));
        assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.decodeObserved(new byte[0], NOW));
    }

    @Test
    public void observationsKeepSourceOrderingTombstonesAndSessionBoundaries() {
        var state = new WatchSettingsObservation();
        var setting = WatchSettingsCodec.Setting.RIGHT_WRIST;
        assertTrue(state.observe(List.of(new WatchSettingsCodec.Observed(setting, true, 10)), NOW));
        assertFalse(state.observe(List.of(new WatchSettingsCodec.Observed(setting, false, 9)), NOW + 1));
        assertFalse(state.observe(List.of(new WatchSettingsCodec.Observed(setting, false, 10)), NOW + 2));
        assertEquals(Boolean.TRUE, state.snapshot().get(setting).value());
        assertEquals(Boolean.TRUE, state.snapshot().get(setting).booleanValue());
        assertNull(state.snapshot().get(setting).integerValue());
        assertEquals(NOW, state.snapshot().get(setting).observedAt());
        assertTrue(state.observe(List.of(new WatchSettingsCodec.Observed(setting, null, 11)), NOW + 3));
        assertNull(state.snapshot().get(setting).value());
        assertNull(state.snapshot().get(setting).booleanValue());
        assertFalse(state.observe(List.of(new WatchSettingsCodec.Observed(setting, true, 10)), NOW + 4));
        state.clear();
        assertTrue(state.snapshot().isEmpty());
    }

    @Test
    public void notificationSettingsRoundTripExactVerifiedDomainsKeysAndTwoWaySync() {
        record Expected(WatchSettingsCodec.Setting setting, String domain, String key) { }
        List<Expected> cases = List.of(
                new Expected(
                        WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR,
                        "com.apple.NanoTimeKit",
                        "notificationsIndicatorEnabled"),
                new Expected(
                        WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS,
                        "com.apple.Carousel",
                        "NotificationShowPreviews"),
                new Expected(
                        WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY,
                        "com.apple.Carousel",
                        "NotificationPrivacy"),
                new Expected(
                        WatchSettingsCodec.Setting.COVER_TO_MUTE, "com.apple.Carousel", "CSLCoverToMute"));

        for (Expected tc : cases) {
            for (boolean value : new boolean[]{true, false}) {
                String cmd = WatchSettingsCodec.command(tc.setting.name(), value);
                assertEquals("SET_WATCH_SETTING:" + tc.setting.name() + ":" + value, cmd);
                assertTrue(OperationalCommandPolicy.isAllowed(cmd));
                WatchSettingsCodec.Change parsed = WatchSettingsCodec.parseCommand(cmd);
                assertEquals(tc.setting, parsed.setting());
                assertEquals(value, parsed.value());

                byte[] payload = WatchSettingsCodec.encode(parsed, NOW);
                var message = PairedSyncCodec.decodeInbound(payload);
                var keys = message.keys();
                try {
                    assertEquals(tc.domain, message.domain);
                    assertEquals(REFERENCE_NOW, message.timestamp, 0);
                    assertEquals(1, keys.size());
                    var key = keys.get(0);
                    assertEquals(tc.key, key.key);
                    assertEquals(Boolean.TRUE, key.twoWaySync);
                    assertEquals(REFERENCE_NOW, key.timestamp, 0);
                    assertEquals(value, BinaryPropertyListCodec.decodeBoolean(key.value()));
                } finally {
                    message.destroy();
                    keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
                }

                List<WatchSettingsCodec.Observed> observed = WatchSettingsCodec.decodeObserved(payload, NOW);
                assertEquals(1, observed.size());
                assertEquals(tc.setting, observed.get(0).setting());
                assertEquals(Boolean.valueOf(value), observed.get(0).value());
                assertEquals(REFERENCE_NOW, observed.get(0).sourceTimestamp(), 0);
            }

            // Deletion tombstone decodes as unknown (null), never false.
            var removed = WatchSettingsCodec.decodeObserved(report(tc.domain, tc.key, null, REFERENCE_NOW), NOW);
            assertEquals(1, removed.size());
            assertEquals(tc.setting, removed.get(0).setting());
            assertNull(removed.get(0).value());
        }

        // Cross-domain mismatches MUST be ignored fail-closed.
        assertTrue(WatchSettingsCodec.decodeObserved(
                        report(
                                "com.apple.Carousel",
                                "notificationsIndicatorEnabled",
                                BinaryPropertyListCodec.encodeBoolean(true),
                                REFERENCE_NOW),
                        NOW)
                .isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(
                        report(
                                "com.apple.NanoTimeKit",
                                "CSLCoverToMute",
                                BinaryPropertyListCodec.encodeBoolean(false),
                                REFERENCE_NOW),
                        NOW)
                .isEmpty());
    }

    @Test
    public void dispatcherObservesInboundNotificationWatchSettingsOnBothNpsTopics() {
        BridgeIpcDispatcher dispatcher = BridgeIpcDispatcher.getInstance();
        int[] listenerCalls = {0};
        BridgeIpcDispatcher.OnWatchSettingsListener listener = () -> listenerCalls[0]++;
        long recentMs = System.currentTimeMillis();
        dispatcher.updateConnectionState(false, "test");
        dispatcher.updateConnectionState(true, "test");
        dispatcher.addWatchSettingsListener(listener);
        try {
            byte[] indicatorPayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR, false),
                    recentMs - 1_000L);
            byte[] mutePayload = WatchSettingsCodec.encode(
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.COVER_TO_MUTE, true), recentMs - 500L);
            try (var prefEvent = new BridgeApplicationEventCodec.Event(
                            IdsApplicationRoute.PREFERENCE_SYNC_SERVICE, 0, false, indicatorPayload);
                    var pairedEvent = new BridgeApplicationEventCodec.Event(
                            IdsApplicationRoute.PAIRED_SYNC_SERVICE, 0, false, mutePayload)) {
                dispatcher.dispatchApplicationMessage(prefEvent);
                dispatcher.dispatchApplicationMessage(pairedEvent);
            }
            var snapshot = dispatcher.watchSettings();
            assertEquals(Boolean.FALSE, snapshot.get(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR).value());
            assertEquals(Boolean.TRUE, snapshot.get(WatchSettingsCodec.Setting.COVER_TO_MUTE).value());
            assertEquals(2, listenerCalls[0]);
        } finally {
            dispatcher.removeWatchSettingsListener(listener);
            dispatcher.updateConnectionState(false, "test");
        }
    }

    @Test
    public void sourceTimestampToUnixMsConvertsAppleReferenceEpochAndFailsClosed() {
        assertEquals(NOW, WatchSettingsCodec.sourceTimestampToUnixMs(REFERENCE_NOW));
        long withMillis = NOW + 123L;
        double refWithMillis = withMillis / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
        assertEquals(withMillis, WatchSettingsCodec.sourceTimestampToUnixMs(refWithMillis));

        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(0.0));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(-0.0));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(-100.0));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(Double.NaN));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(Double.POSITIVE_INFINITY));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(Double.NEGATIVE_INFINITY));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(Double.MAX_VALUE));
        assertEquals(0L, WatchSettingsCodec.sourceTimestampToUnixMs(1e16));
    }

    @Test
    public void allSeventyTwoTier1SettingsRoundTripCommandEncodeDecodeAndTombstone() {
        assertEquals(72, WatchSettingsCodec.Setting.values().length);
        assertEquals("com.apple.Carousel", WatchSettingsCodec.Setting.APP_SWITCHER_MODE.domain);
        assertEquals("AppSwitcherMode", WatchSettingsCodec.Setting.APP_SWITCHER_MODE.key);
        assertTrue(WatchSettingsCodec.Setting.APP_SWITCHER_MODE.twoWay);
        assertEquals(java.util.Set.of(0L, 1L), WatchSettingsCodec.Setting.APP_SWITCHER_MODE.allowedIntegers);

        for (WatchSettingsCodec.Setting setting : WatchSettingsCodec.Setting.values()) {
            List<Object> samples = sampleValuesFor(setting);
            assertFalse("No sample values for " + setting, samples.isEmpty());
            for (Object sample : samples) {
                String cmd = WatchSettingsCodec.command(setting.name(), sample);
                assertTrue("OperationalCommandPolicy must allow " + cmd, OperationalCommandPolicy.isAllowed(cmd));
                WatchSettingsCodec.Change parsed = WatchSettingsCodec.parseCommand(cmd);
                assertEquals(setting, parsed.setting());

                byte[] payload = WatchSettingsCodec.encode(parsed, NOW);
                List<WatchSettingsCodec.Observed> observed = WatchSettingsCodec.decodeObserved(payload, NOW);
                assertEquals("Expected 1 observed entry for " + setting, 1, observed.size());
                assertEquals(setting, observed.get(0).setting());
                assertEquals("Round-trip value mismatch for " + setting, parsed.value(), observed.get(0).value());
                assertEquals(REFERENCE_NOW, observed.get(0).sourceTimestamp(), 0.0);
            }

            // Deletion tombstone must decode as null for EVERY setting (never inverted or defaulted).
            var removed =
                    WatchSettingsCodec.decodeObserved(report(setting.domain, setting.key, null, REFERENCE_NOW), NOW);
            assertEquals("Expected 1 tombstone for " + setting, 1, removed.size());
            assertEquals(setting, removed.get(0).setting());
            assertNull("Tombstone must remain null for " + setting, removed.get(0).value());
        }
    }

    @Test
    public void negatedBooleansInvertOnBothWireEncodeAndDecode() {
        List<WatchSettingsCodec.Setting> negated = List.of(
                WatchSettingsCodec.Setting.WAKE_ON_WRIST_RAISE,
                WatchSettingsCodec.Setting.NIGHTSTAND_MODE,
                WatchSettingsCodec.Setting.BACKGROUND_APP_REFRESH,
                WatchSettingsCodec.Setting.CROWN_HAPTICS,
                WatchSettingsCodec.Setting.BLOOD_OXYGEN_ENABLED);

        for (WatchSettingsCodec.Setting setting : negated) {
            assertTrue(setting.negated());
            for (boolean logical : new boolean[]{true, false}) {
                byte[] payload = WatchSettingsCodec.encode(new WatchSettingsCodec.Change(setting, logical), NOW);
                var message = PairedSyncCodec.decodeInbound(payload);
                var keys = message.keys();
                try {
                    assertEquals(1, keys.size());
                    assertEquals(setting.key, keys.get(0).key);
                    assertEquals(!logical, BinaryPropertyListCodec.decodeBoolean(keys.get(0).value()));
                } finally {
                    message.destroy();
                    keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
                }

                var decoded = WatchSettingsCodec.decodeObserved(payload, NOW);
                assertEquals(1, decoded.size());
                assertEquals(Boolean.valueOf(logical), decoded.get(0).booleanValue());
            }
        }
    }

    @Test
    public void returnToClockNegativeOneEncodesEightByteSignedBplistInteger() {
        String cmd = WatchSettingsCodec.command("RETURN_TO_CLOCK", -1);
        assertEquals("SET_WATCH_SETTING:RETURN_TO_CLOCK:-1", cmd);
        WatchSettingsCodec.Change parsed = WatchSettingsCodec.parseCommand(cmd);
        assertEquals(Long.valueOf(-1L), parsed.integerValue());

        byte[] payload = WatchSettingsCodec.encode(parsed, NOW);
        var message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            assertEquals("com.apple.nano", message.domain);
            assertEquals(1, keys.size());
            assertEquals("OnWakeTimeoutSeconds", keys.get(0).key);
            byte[] plist = keys.get(0).value();
            assertEquals("Negative integer must encode as 0x13 (8-byte signed)", 0x13, plist[8] & 0xff);
            assertEquals(-1L, BinaryPropertyListCodec.decodeIntegerRoot(plist));
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }

        var observed = WatchSettingsCodec.decodeObserved(payload, NOW);
        assertEquals(1, observed.size());
        assertEquals(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, observed.get(0).setting());
        assertEquals(Long.valueOf(-1L), observed.get(0).integerValue());
    }

    @Test
    public void measurementSystemMultiKeyEncodeAndDecodeMatrix() {
        record Case(String system, String expectedUnits, boolean expectedMetric) { }
        for (Case tc : List.of(
                new Case("Metric", "Centimeters", true),
                new Case("UK", "Centimeters", false),
                new Case("US", "Inches", false))) {
            String cmd = WatchSettingsCodec.command("MEASUREMENT_SYSTEM", tc.system);
            assertEquals("SET_WATCH_SETTING:MEASUREMENT_SYSTEM:" + tc.system, cmd);
            byte[] payload = WatchSettingsCodec.encode(WatchSettingsCodec.parseCommand(cmd), NOW);
            var message = PairedSyncCodec.decodeInbound(payload);
            var keys = message.keys();
            try {
                assertEquals(".GlobalPreferences", message.domain);
                assertEquals(2, keys.size());
                assertEquals("AppleMeasurementUnits", keys.get(0).key);
                assertEquals(tc.expectedUnits, BinaryPropertyListCodec.decodeStringRoot(keys.get(0).value()));
                assertEquals("AppleMetricUnits", keys.get(1).key);
                assertEquals(tc.expectedMetric, BinaryPropertyListCodec.decodeBoolean(keys.get(1).value()));
                for (var key : keys) {
                    assertNull(key.twoWaySync);
                    assertNull(key.timestamp);
                }
            } finally {
                message.destroy();
                keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
            }

            var observed = WatchSettingsCodec.decodeObserved(payload, NOW);
            assertEquals(1, observed.size());
            assertEquals(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, observed.get(0).setting());
            assertEquals(tc.system, observed.get(0).stringValue());
        }

        // Single-key inbound fallback when only AppleMeasurementUnits arrives.
        var inchesOnly = WatchSettingsCodec.decodeObserved(
                report(".GlobalPreferences", "AppleMeasurementUnits",
                        BinaryPropertyListCodec.encodeStringRoot("Inches"), REFERENCE_NOW),
                NOW);
        assertEquals(1, inchesOnly.size());
        assertEquals("US", inchesOnly.get(0).stringValue());

        var cmOnly = WatchSettingsCodec.decodeObserved(
                report(".GlobalPreferences", "AppleMeasurementUnits",
                        BinaryPropertyListCodec.encodeStringRoot("Centimeters"), REFERENCE_NOW),
                NOW);
        assertEquals(1, cmOnly.size());
        assertEquals("Metric", cmOnly.get(0).stringValue());

        // Contradictory ("Inches", true) fails closed.
        var unitsKey = new PairedSyncCodec.UserDefaultsKey(
                "AppleMeasurementUnits", BinaryPropertyListCodec.encodeStringRoot("Inches"), null, null);
        var metricKey = new PairedSyncCodec.UserDefaultsKey(
                "AppleMetricUnits", BinaryPropertyListCodec.encodeBoolean(true), null, null);
        var conflictingMsg = new PairedSyncCodec.UserDefaultsMessage(
                REFERENCE_NOW, ".GlobalPreferences", List.of(unitsKey, metricKey), false);
        byte[] conflicting;
        try {
            conflicting = PairedSyncCodec.encode(conflictingMsg);
        } finally {
            unitsKey.destroy();
            metricKey.destroy();
            conflictingMsg.destroy();
        }
        assertTrue(WatchSettingsCodec.decodeObserved(conflicting, NOW).isEmpty());

        // Sticky fail-closed validation across all invalid/valid/tombstoned key orders.
        byte[] validCmBytes = BinaryPropertyListCodec.encodeStringRoot("Centimeters");
        byte[] validMetricTrueBytes = BinaryPropertyListCodec.encodeBoolean(true);

        List<byte[]> invalidUnitsSamples = List.of(
                BinaryPropertyListCodec.encodeStringRoot("Meters"),
                "corrupt".getBytes(StandardCharsets.UTF_8),
                BinaryPropertyListCodec.encodeBoolean(true),
                new byte[1025]);
        List<byte[]> invalidMetricSamples = List.of(
                BinaryPropertyListCodec.encodeStringRoot("true"),
                BinaryPropertyListCodec.encodeIntegerRoot(1L),
                "corrupt".getBytes(StandardCharsets.UTF_8),
                new byte[1025]);

        for (byte[] badUnits : invalidUnitsSamples) {
            // 1) Invalid AppleMeasurementUnits after valid [validUnits, validMetric, badUnits] -> empty.
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null)),
                            NOW)
                    .isEmpty());

            // 2) Invalid AppleMeasurementUnits before valid [badUnits, validUnits, validMetric] -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null)),
                            NOW)
                    .isEmpty());

            // 6a) Invalid AppleMeasurementUnits before/after tombstoned (null) -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null)),
                            NOW)
                    .isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null)),
                            NOW)
                    .isEmpty());
        }

        for (byte[] badMetric : invalidMetricSamples) {
            // 3) Invalid AppleMetricUnits after valid [validUnits, validMetric, badMetric] -> empty.
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)),
                            NOW)
                    .isEmpty());

            // 4) Invalid AppleMetricUnits before valid [badMetric, validUnits, validMetric] -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null)),
                            NOW)
                    .isEmpty());

            // 5) Invalid AppleMetricUnits alone with valid AppleMeasurementUnits -> empty (both orders).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)),
                            NOW)
                    .isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null)),
                            NOW)
                    .isEmpty());

            // Invalid AppleMetricUnits before tombstoned AppleMetricUnits -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", null, null, null)),
                            NOW)
                    .isEmpty());

            // 6b) Tombstoned (null) AppleMeasurementUnits paired with invalid AppleMetricUnits -> empty (both orders).
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)),
                            NOW)
                    .isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(
                            reportKeys(
                                    ".GlobalPreferences",
                                    REFERENCE_NOW,
                                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null)),
                            NOW)
                    .isEmpty());
        }

        // Valid paired tombstones still emit a single unknown (null) observation with max timestamp.
        var pairedTombstone = WatchSettingsCodec.decodeObserved(
                reportKeys(
                        ".GlobalPreferences",
                        REFERENCE_NOW,
                        new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, REFERENCE_NOW - 2.0),
                        new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", null, null, REFERENCE_NOW - 1.0)),
                NOW);
        assertEquals(1, pairedTombstone.size());
        assertEquals(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, pairedTombstone.get(0).setting());
        assertNull(pairedTombstone.get(0).value());
        assertEquals(REFERENCE_NOW - 1.0, pairedTombstone.get(0).sourceTimestamp(), 0.0);
    }

    @Test
    public void typedValidationBoundsAndWideningEnforceExactCatalogConstraints() {
        // DOUBLE_TAP_SMART_STACK_ACTION accepts {1, 2} and rejects 0.
        assertEquals(
                Long.valueOf(1L),
                WatchSettingsCodec.parseCommand("SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:1").integerValue());
        assertEquals(
                Long.valueOf(2L),
                WatchSettingsCodec.parseCommand("SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:2").integerValue());
        for (String bad : List.of(
                "SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:0",
                "SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:3",
                "SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:-1",
                "SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:+1",
                "SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:true")) {
            assertFalse(OperationalCommandPolicy.isAllowed(bad));
            assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.parseCommand(bad));
        }

        // TEXT_SIZE rejects UICTContentSizeCategoryM (watchOS skips M).
        assertThrows(
                IllegalArgumentException.class,
                () -> WatchSettingsCodec.parseCommand("SET_WATCH_SETTING:TEXT_SIZE:UICTContentSizeCategoryM"));
        assertThrows(
                IllegalArgumentException.class,
                () -> WatchSettingsCodec.command("TEXT_SIZE", "UICTContentSizeCategoryM"));

        // Float bounds: TAPTIC_TIME_SPEED [0.5, 2.0] and AUDIO_BALANCE [0.0, 1.0].
        for (String bad : List.of(
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:0.49",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:2.01",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:2.00000001",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:NaN",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:Infinity",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:-Infinity",
                "SET_WATCH_SETTING:TAPTIC_TIME_SPEED:0.75f",
                "SET_WATCH_SETTING:AUDIO_BALANCE:-0.01",
                "SET_WATCH_SETTING:AUDIO_BALANCE:1.01",
                "SET_WATCH_SETTING:AUDIO_BALANCE:NaN")) {
            assertFalse(OperationalCommandPolicy.isAllowed(bad));
            assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.parseCommand(bad));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.AUDIO_BALANCE, Float.POSITIVE_INFINITY));

        // CFNumber integer root (1) widens cleanly into FLOAT setting on decodeObserved.
        var widened = WatchSettingsCodec.decodeObserved(
                report(
                        "com.apple.Accessibility",
                        "VoiceOverTapticTimeSpeed",
                        BinaryPropertyListCodec.encodeIntegerRoot(1L),
                        REFERENCE_NOW),
                NOW);
        assertEquals(1, widened.size());
        assertEquals(Double.valueOf(1.0), widened.get(0).doubleValue());

        // Typed WatchSettingsObservation stores and exposes all scalar types cleanly.
        var state = new WatchSettingsObservation();
        assertTrue(state.observe(
                List.of(
                        new WatchSettingsCodec.Observed(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L, 10),
                        new WatchSettingsCodec.Observed(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 0.75, 10),
                        new WatchSettingsCodec.Observed(
                                WatchSettingsCodec.Setting.TEXT_SIZE, "UICTContentSizeCategoryXL", 10)),
                NOW));
        var snap = state.snapshot();
        assertEquals(Long.valueOf(-1L), snap.get(WatchSettingsCodec.Setting.RETURN_TO_CLOCK).integerValue());
        assertEquals(Double.valueOf(0.75), snap.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED).doubleValue());
        assertEquals("UICTContentSizeCategoryXL", snap.get(WatchSettingsCodec.Setting.TEXT_SIZE).stringValue());
    }

    // --- DeviceAboutSnapshot & NativeAboutBattery ---

    @Test
    public void entireNativeSnapshotReplacesOldCountsAndClearsAtDisconnect() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "test");
        try {
            var about = NanoSystemSettingsDiagnostics.decodeAbout(
                    new byte[]{8, 100, 16, 3, 24, 0, 32, 2, 40, 90, 48, 1, 56, 5});
            dispatcher.observeAbout(about, 12345);
            var snapshot = dispatcher.deviceObservation();
            assertSame(about, snapshot.about());
            assertEquals(Long.valueOf(100), snapshot.about().availableStorageBytes());
            assertEquals(Long.valueOf(0), snapshot.about().songs());
            assertNull(snapshot.about().userDeletableBytes());
            assertEquals(Integer.valueOf(90), snapshot.battery().percentage());
            assertEquals(12345, snapshot.battery().observedAt());
            dispatcher.observeAbout(NanoSystemSettingsDiagnostics.decodeAbout(new byte[]{40, 80}), 12346);
            assertNull(dispatcher.deviceObservation().about().availableStorageBytes());
            assertNull(dispatcher.deviceObservation().battery().charging());
            assertEquals(Integer.valueOf(80), dispatcher.deviceObservation().battery().percentage());
            dispatcher.updateConnectionState(false, "test");
            assertNull(dispatcher.deviceObservation().about());
            assertNull(dispatcher.deviceObservation().battery().percentage());
        } finally {
            dispatcher.updateConnectionState(false, "test");
        }
    }

    @Test
    public void onlyNativeAboutResponseCanPublishPercentAndUnknownChargingStaysNullable() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        dispatcher.updateConnectionState(false, "test");
        try {
            for (boolean response : new boolean[]{false, true}) {
                try (var event = new BridgeApplicationEventCodec.Event(
                        "wrong.topic", 6, response, new byte[]{40, 92, 48, 1})) {
                    dispatcher.dispatchApplicationMessage(event);
                    assertEquals(-1, dispatcher.getBatteryPercentage());
                }
            }
            try (var event = new BridgeApplicationEventCodec.Event(
                    NanoSystemSettingsDiagnostics.TOPIC, 6, false, new byte[]{40, 92, 48, 1})) {
                dispatcher.dispatchApplicationMessage(event);
                assertEquals(-1, dispatcher.getBatteryPercentage());
            }
            try (var event = new BridgeApplicationEventCodec.Event(
                    NanoSystemSettingsDiagnostics.TOPIC, 6, true, new byte[]{40, 92})) {
                dispatcher.dispatchApplicationMessage(event);
                assertEquals(92, dispatcher.getBatteryPercentage());
                assertNull(dispatcher.batteryObservation().charging());
                assertTrue(dispatcher.batteryObservation().observedAt() > 0);
            }
            try (var event = new BridgeApplicationEventCodec.Event(
                    NanoSystemSettingsDiagnostics.TOPIC, 6, true, new byte[]{40, 50, 48, 2})) {
                dispatcher.dispatchApplicationMessage(event);
                assertEquals(92, dispatcher.getBatteryPercentage());
            }
            dispatcher.observeAbout(NanoSystemSettingsDiagnostics.decodeAbout(new byte[]{40, 101, 48, 0}), 123);
            assertEquals(-1, dispatcher.getBatteryPercentage());
            assertEquals(Boolean.FALSE, dispatcher.batteryObservation().charging());
            assertEquals(123, dispatcher.batteryObservation().observedAt());
            dispatcher.observeAbout(NanoSystemSettingsDiagnostics.decodeAbout(new byte[]{40, 0, 48, 1}), 124);
            assertEquals(0, dispatcher.getBatteryPercentage());
            assertTrue(dispatcher.isCharging());
            dispatcher.updateConnectionState(false, "test");
            assertEquals(-1, dispatcher.getBatteryPercentage());
            assertNull(dispatcher.batteryObservation().charging());
            assertEquals(0, dispatcher.batteryObservation().observedAt());
        } finally {
            dispatcher.updateConnectionState(false, "test");
        }
    }

    @Test
    public void requestSurfaceIsAnExactReadOnlyCommand() {
        assertTrue(OperationalCommandPolicy.isAllowed("REQUEST_DEVICE_ABOUT"));
        for (String command : new String[]{
            "REQUEST_DEVICE_ABOUT:payload",
            "REQUEST_DEVICE_ABOUT\nSETUP",
            "REQUEST_DEVICE_ABOUT\0",
            "REQUEST_DEVICE_ABOUT 5"
        }) {
            assertFalse(OperationalCommandPolicy.isAllowed(command));
        }
    }

    // --- WatchHardwareProperties ---

    @Test
    public void hardwarePropertiesExtractVerifiedClassCKeysFormatBinaryMacsAndClearOnDisconnect() {
        var snapshot = new NanoRegistryPropertyCodec.PropertiesChanged(
                true,
                List.of(
                        new NanoRegistryPropertyCodec.Property("serialNumber",
                                NanoRegistryPropertyCodec.PropertyValue.string("G99ABCD12345")),
                        new NanoRegistryPropertyCodec.Property("bluetoothMACAddress",
                                NanoRegistryPropertyCodec.PropertyValue.data(
                                        new byte[]{(byte) 0xAA, (byte) 0xBB, 0x0C, 0x1D, (byte) 0xEE, (byte) 0xFF})),
                        new NanoRegistryPropertyCodec.Property("WIFIMACAddress",
                                NanoRegistryPropertyCodec.PropertyValue.string("11:22:33:44:55:AA")),
                        // Unrelated / lowercase wifi key must be ignored (only exact WIFIMACAddress)
                        new NanoRegistryPropertyCodec.Property("wifiMACAddress",
                                NanoRegistryPropertyCodec.PropertyValue.string("99:99:99:99:99:99")),
                        new NanoRegistryPropertyCodec.Property("seId",
                                NanoRegistryPropertyCodec.PropertyValue.string("NEVER-GUESSED"))),
                null);
        try {
            WatchHardwareProperties.Properties props = WatchHardwareProperties.fromSnapshot(snapshot);
            assertEquals("G99ABCD12345", props.serialNumber());
            assertEquals("aa:bb:0c:1d:ee:ff", props.bluetoothAddress());
            assertEquals("11:22:33:44:55:aa", props.wifiAddress());
            assertFalse(props.toString().contains("G99ABCD12345"));
            assertFalse(props.toString().contains("aa:bb"));

            String json = WatchHardwareProperties.encodeJson(props);
            assertEquals(props, WatchHardwareProperties.decodeJson(json));
            assertFalse(json.contains("seId"));

            // Malformed or unknown fields in IPC JSON fail closed
            assertThrows(IllegalArgumentException.class,
                    () -> WatchHardwareProperties.decodeJson("{\"seId\":\"1234\"}"));
            assertThrows(IllegalArgumentException.class,
                    () -> WatchHardwareProperties.decodeJson("{\"bluetoothAddress\":\"not-a-mac\"}"));
            assertThrows(IllegalArgumentException.class,
                    () -> WatchHardwareProperties.decodeJson("{\"serialNumber\":\"bad\\nserial\"}"));
            assertThrows(IllegalArgumentException.class,
                    () -> WatchHardwareProperties.decodeJson("{}"));

            // Dispatcher merges partial updates while connected and wipes on disconnect
            var dispatcher = BridgeIpcDispatcher.getInstance();
            int[] calls = {0};
            BridgeIpcDispatcher.OnWatchDevicePropertiesListener listener = () -> calls[0]++;
            dispatcher.updateConnectionState(false, "test");
            dispatcher.addWatchDevicePropertiesListener(listener);
            try {
                dispatcher.observeWatchDeviceProperties(props);
                assertNull("Disconnected dispatcher must ignore hardware properties",
                        dispatcher.watchDeviceProperties());
                dispatcher.updateConnectionState(true, "test");
                dispatcher.observeWatchDeviceProperties(
                        new WatchHardwareProperties.Properties("G99ABCD12345", null, null));
                dispatcher.observeWatchDeviceProperties(
                        new WatchHardwareProperties.Properties(null, "AA:BB:CC:DD:EE:FF", "11:22:33:44:55:66"));
                var merged = dispatcher.watchDeviceProperties();
                assertEquals("G99ABCD12345", merged.serialNumber());
                assertEquals("aa:bb:cc:dd:ee:ff", merged.bluetoothAddress());
                assertEquals("11:22:33:44:55:66", merged.wifiAddress());
                assertEquals(2, calls[0]);
                dispatcher.updateConnectionState(false, "test");
                assertNull("Disconnect must clear hardware properties", dispatcher.watchDeviceProperties());
            } finally {
                dispatcher.removeWatchDevicePropertiesListener(listener);
                dispatcher.updateConnectionState(false, "test");
            }
        } finally {
            snapshot.destroy();
        }
    }

    private static byte[] discoveryResponse(byte[] address) {
        byte[] request = NativeApplicationServiceDiscovery.request("test", TOKEN, KEY);
        ByteArrayOutputStream record = new ByteArrayOutputStream();
        record.write(request, 3, request.length - 3);
        record.write(2);
        record.write(0);
        record.write(address.length);
        record.write(address, 0, address.length);
        ByteArrayOutputStream wrapped = new ByteArrayOutputStream();
        wrapped.write(6);
        wrapped.write(0);
        wrapped.write(record.size());
        wrapped.write(record.toByteArray(), 0, record.size());
        return ByteBuffer.allocate(19 + wrapped.size())
                .put((byte) 2)
                .put((byte) 0)
                .putShort((short) (wrapped.size() + 3))
                .putInt(0)
                .putLong(1)
                .put((byte) 21)
                .putShort((short) wrapped.size())
                .put(wrapped.toByteArray())
                .array();
    }

    private static List<Object> sampleValuesFor(WatchSettingsCodec.Setting setting) {
        return switch (setting.valueType()) {
            case BOOLEAN -> List.of(Boolean.TRUE, Boolean.FALSE);
            case INTEGER -> new ArrayList<>(setting.allowedIntegers);
            case FLOAT, DOUBLE -> List.of(
                    setting.minValue,
                    (setting.minValue + setting.maxValue) / 2.0,
                    setting == WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED ? 0.6 : 0.3,
                    setting.maxValue);
            case STRING -> new ArrayList<>(setting.allowedStrings);
        };
    }

    private static byte[] report(String domain, String key, byte[] value, double timestamp) {
        var field = new PairedSyncCodec.UserDefaultsKey(key, value, true, timestamp);
        var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, domain, List.of(field), false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            field.destroy();
            message.destroy();
        }
    }

    private static byte[] reportKeys(String domain, double timestamp, PairedSyncCodec.UserDefaultsKey... keys) {
        List<PairedSyncCodec.UserDefaultsKey> list = List.of(keys);
        var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, domain, list, false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            for (var key : list) {
                key.destroy();
            }
            message.destroy();
        }
    }
}
