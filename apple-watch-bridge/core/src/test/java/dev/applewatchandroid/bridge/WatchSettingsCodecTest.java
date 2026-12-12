package dev.applewatchandroid.bridge;

import org.junit.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class WatchSettingsCodecTest {
    private static final long NOW = 1791253000000L;
    private static final double REFERENCE_NOW = 812945800.0;

    @Test public void nativeOrientationUsesAppleEpochAndRootPlistBoolean() {
        byte[] payload = WatchSettingsCodec.encode(new WatchSettingsCodec.Change(
                WatchSettingsCodec.Setting.RIGHT_WRIST, true), NOW);
        assertEquals(0x09, payload[0]);
        assertEquals(REFERENCE_NOW, ByteBuffer.wrap(payload, 1, 8)
                .order(ByteOrder.LITTLE_ENDIAN).getDouble(), 0);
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
            assertArrayEquals(hex("62706c697374303009080000000000000101000000000000000100000000000000000000000000000009"), key.value());
        } finally { message.destroy(); keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy); }
    }

    @Test public void clockFormatHasBothForceFlagsAndNoTwoWayMutation() {
        byte[] payload = WatchSettingsCodec.encode(new WatchSettingsCodec.Change(
                WatchSettingsCodec.Setting.TIME_24_HOUR, false), NOW);
        var message = PairedSyncCodec.decodeInbound(payload);
        var keys = message.keys();
        try {
            assertEquals(".GlobalPreferences", message.domain);
            assertEquals("AppleICUForce24HourTime", keys.get(0).key);
            assertFalse(BinaryPropertyListCodec.decodeBoolean(keys.get(0).value()));
            assertEquals("AppleICUForce12HourTime", keys.get(1).key);
            assertTrue(BinaryPropertyListCodec.decodeBoolean(keys.get(1).value()));
            for (var key : keys) { assertNull(key.twoWaySync); assertNull(key.timestamp); }
        } finally { message.destroy(); keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy); }
    }

    @Test public void malformedUnknownOrDestructiveCommandsCannotReachNps() {
        for (String command : List.of("SET_WATCH_SETTING:RIGHT_WRIST:YES",
                "SET_WATCH_SETTING:RIGHT_WRIST:true:extra", "SET_WATCH_SETTING:ERASE_DATA:true",
                "SET_WATCH_SETTING:RIGHT_WRIST:true\nSTOP", "SET_WATCH_SETTING:RIGHT_WRIST:")) {
            assertFalse(OperationalCommandPolicy.isAllowed(command));
            assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.parseCommand(command));
        }
        assertTrue(OperationalCommandPolicy.isAllowed("SET_WATCH_SETTING:INVERT_SCREEN:false"));
    }

    @Test public void inboundUnknownRemovedWrongDomainAndBadValuesStayUnknown() {
        assertTrue(WatchSettingsCodec.decodeObserved(report("com.apple.Carousel", "wornOnRightArm",
                BinaryPropertyListCodec.encodeBoolean(true), REFERENCE_NOW), NOW).isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(report("com.apple.nano", "wornOnRightArm",
                "right".getBytes(), REFERENCE_NOW), NOW).isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(report("com.apple.nano", "wornOnRightArm",
                BinaryPropertyListCodec.encodeDictionary(Map.of("value", true)), REFERENCE_NOW), NOW).isEmpty());
        var removed = WatchSettingsCodec.decodeObserved(report("com.apple.nano", "wornOnRightArm", null, REFERENCE_NOW), NOW);
        assertEquals(1, removed.size()); assertNull(removed.get(0).value());
        assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.decodeObserved(
                report("com.apple.nano", "wornOnRightArm", BinaryPropertyListCodec.encodeBoolean(true), NOW / 1000.0), NOW));
        assertThrows(IllegalArgumentException.class, () -> WatchSettingsCodec.decodeObserved(new byte[0], NOW));
    }

    @Test public void observationsKeepSourceOrderingTombstonesAndSessionBoundaries() {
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
        state.clear(); assertTrue(state.snapshot().isEmpty());
    }

    @Test public void notificationSettingsRoundTripExactVerifiedDomainsKeysAndTwoWaySync() {
        record Expected(WatchSettingsCodec.Setting setting, String domain, String key) { }
        List<Expected> cases = List.of(
                new Expected(WatchSettingsCodec.Setting.NOTIFICATION_INDICATOR,
                        "com.apple.NanoTimeKit", "notificationsIndicatorEnabled"),
                new Expected(WatchSettingsCodec.Setting.NOTIFICATION_SHOW_PREVIEWS,
                        "com.apple.Carousel", "NotificationShowPreviews"),
                new Expected(WatchSettingsCodec.Setting.NOTIFICATION_PRIVACY,
                        "com.apple.Carousel", "NotificationPrivacy"),
                new Expected(WatchSettingsCodec.Setting.COVER_TO_MUTE,
                        "com.apple.Carousel", "CSLCoverToMute"));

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
        assertTrue(WatchSettingsCodec.decodeObserved(report("com.apple.Carousel", "notificationsIndicatorEnabled",
                BinaryPropertyListCodec.encodeBoolean(true), REFERENCE_NOW), NOW).isEmpty());
        assertTrue(WatchSettingsCodec.decodeObserved(report("com.apple.NanoTimeKit", "CSLCoverToMute",
                BinaryPropertyListCodec.encodeBoolean(false), REFERENCE_NOW), NOW).isEmpty());
    }

    @Test public void dispatcherObservesInboundNotificationWatchSettingsOnBothNpsTopics() {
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
                    new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.COVER_TO_MUTE, true),
                    recentMs - 500L);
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

    @Test public void sourceTimestampToUnixMsConvertsAppleReferenceEpochAndFailsClosed() {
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

    @Test public void allSeventyOneTier1SettingsRoundTripCommandEncodeDecodeAndTombstone() {
        assertEquals(71, WatchSettingsCodec.Setting.values().length);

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
            var removed = WatchSettingsCodec.decodeObserved(
                    report(setting.domain, setting.key, null, REFERENCE_NOW), NOW);
            assertEquals("Expected 1 tombstone for " + setting, 1, removed.size());
            assertEquals(setting, removed.get(0).setting());
            assertNull("Tombstone must remain null for " + setting, removed.get(0).value());
        }
    }

    @Test public void negatedBooleansInvertOnBothWireEncodeAndDecode() {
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

    @Test public void returnToClockNegativeOneEncodesEightByteSignedBplistInteger() {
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

    @Test public void measurementSystemMultiKeyEncodeAndDecodeMatrix() {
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
                        BinaryPropertyListCodec.encodeStringRoot("Inches"), REFERENCE_NOW), NOW);
        assertEquals(1, inchesOnly.size());
        assertEquals("US", inchesOnly.get(0).stringValue());

        var cmOnly = WatchSettingsCodec.decodeObserved(
                report(".GlobalPreferences", "AppleMeasurementUnits",
                        BinaryPropertyListCodec.encodeStringRoot("Centimeters"), REFERENCE_NOW), NOW);
        assertEquals(1, cmOnly.size());
        assertEquals("Metric", cmOnly.get(0).stringValue());

        // Contradictory ("Inches", true) fails closed.
        var unitsKey = new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits",
                BinaryPropertyListCodec.encodeStringRoot("Inches"), null, null);
        var metricKey = new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits",
                BinaryPropertyListCodec.encodeBoolean(true), null, null);
        var conflictingMsg = new PairedSyncCodec.UserDefaultsMessage(
                REFERENCE_NOW, ".GlobalPreferences", List.of(unitsKey, metricKey), false);
        byte[] conflicting;
        try { conflicting = PairedSyncCodec.encode(conflictingMsg); }
        finally { unitsKey.destroy(); metricKey.destroy(); conflictingMsg.destroy(); }
        assertTrue(WatchSettingsCodec.decodeObserved(conflicting, NOW).isEmpty());

        // Sticky fail-closed validation across all invalid/valid/tombstoned key orders.
        byte[] validCmBytes = BinaryPropertyListCodec.encodeStringRoot("Centimeters");
        byte[] validMetricTrueBytes = BinaryPropertyListCodec.encodeBoolean(true);

        List<byte[]> invalidUnitsSamples = List.of(
                BinaryPropertyListCodec.encodeStringRoot("Meters"),
                "corrupt".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                BinaryPropertyListCodec.encodeBoolean(true),
                new byte[1025]);
        List<byte[]> invalidMetricSamples = List.of(
                BinaryPropertyListCodec.encodeStringRoot("true"),
                BinaryPropertyListCodec.encodeIntegerRoot(1L),
                "corrupt".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                new byte[1025]);

        for (byte[] badUnits : invalidUnitsSamples) {
            // 1) Invalid AppleMeasurementUnits after valid [validUnits, validMetric, badUnits] -> empty.
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null)), NOW).isEmpty());

            // 2) Invalid AppleMeasurementUnits before valid [badUnits, validUnits, validMetric] -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null)), NOW).isEmpty());

            // 6a) Invalid AppleMeasurementUnits before/after tombstoned (null) -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null)), NOW).isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", badUnits, null, null)), NOW).isEmpty());
        }

        for (byte[] badMetric : invalidMetricSamples) {
            // 3) Invalid AppleMetricUnits after valid [validUnits, validMetric, badMetric] -> empty.
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)), NOW).isEmpty());

            // 4) Invalid AppleMetricUnits before valid [badMetric, validUnits, validMetric] -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", validMetricTrueBytes, null, null)), NOW).isEmpty());

            // 5) Invalid AppleMetricUnits alone with valid AppleMeasurementUnits -> empty (both orders).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)), NOW).isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null)), NOW).isEmpty());

            // Invalid AppleMetricUnits before tombstoned AppleMetricUnits -> empty (sticky).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", validCmBytes, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", null, null, null)), NOW).isEmpty());

            // 6b) Tombstoned (null) AppleMeasurementUnits paired with invalid AppleMetricUnits -> empty (both orders).
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null)), NOW).isEmpty());
            assertTrue(WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                    new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", badMetric, null, null),
                    new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, null)), NOW).isEmpty());
        }

        // Valid paired tombstones still emit a single unknown (null) observation with max timestamp.
        var pairedTombstone = WatchSettingsCodec.decodeObserved(reportKeys(".GlobalPreferences", REFERENCE_NOW,
                new PairedSyncCodec.UserDefaultsKey("AppleMeasurementUnits", null, null, REFERENCE_NOW - 2.0),
                new PairedSyncCodec.UserDefaultsKey("AppleMetricUnits", null, null, REFERENCE_NOW - 1.0)), NOW);
        assertEquals(1, pairedTombstone.size());
        assertEquals(WatchSettingsCodec.Setting.MEASUREMENT_SYSTEM, pairedTombstone.get(0).setting());
        assertNull(pairedTombstone.get(0).value());
        assertEquals(REFERENCE_NOW - 1.0, pairedTombstone.get(0).sourceTimestamp(), 0.0);
    }

    @Test public void typedValidationBoundsAndWideningEnforceExactCatalogConstraints() {
        // DOUBLE_TAP_SMART_STACK_ACTION accepts {1, 2} and rejects 0.
        assertEquals(Long.valueOf(1L),
                WatchSettingsCodec.parseCommand("SET_WATCH_SETTING:DOUBLE_TAP_SMART_STACK_ACTION:1").integerValue());
        assertEquals(Long.valueOf(2L),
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
        assertThrows(IllegalArgumentException.class,
                () -> WatchSettingsCodec.parseCommand("SET_WATCH_SETTING:TEXT_SIZE:UICTContentSizeCategoryM"));
        assertThrows(IllegalArgumentException.class,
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
        assertThrows(IllegalArgumentException.class,
                () -> new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> new WatchSettingsCodec.Change(WatchSettingsCodec.Setting.AUDIO_BALANCE, Float.POSITIVE_INFINITY));

        // CFNumber integer root (1) widens cleanly into FLOAT setting on decodeObserved.
        var widened = WatchSettingsCodec.decodeObserved(
                report("com.apple.Accessibility", "VoiceOverTapticTimeSpeed",
                        BinaryPropertyListCodec.encodeIntegerRoot(1L), REFERENCE_NOW), NOW);
        assertEquals(1, widened.size());
        assertEquals(Double.valueOf(1.0), widened.get(0).doubleValue());

        // Typed WatchSettingsObservation stores and exposes all scalar types cleanly.
        var state = new WatchSettingsObservation();
        assertTrue(state.observe(List.of(
                new WatchSettingsCodec.Observed(WatchSettingsCodec.Setting.RETURN_TO_CLOCK, -1L, 10),
                new WatchSettingsCodec.Observed(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED, 0.75, 10),
                new WatchSettingsCodec.Observed(WatchSettingsCodec.Setting.TEXT_SIZE, "UICTContentSizeCategoryXL", 10)
        ), NOW));
        var snap = state.snapshot();
        assertEquals(Long.valueOf(-1L), snap.get(WatchSettingsCodec.Setting.RETURN_TO_CLOCK).integerValue());
        assertEquals(Double.valueOf(0.75), snap.get(WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED).doubleValue());
        assertEquals("UICTContentSizeCategoryXL", snap.get(WatchSettingsCodec.Setting.TEXT_SIZE).stringValue());
    }

    private static List<Object> sampleValuesFor(WatchSettingsCodec.Setting setting) {
        return switch (setting.valueType()) {
            case BOOLEAN -> List.of(Boolean.TRUE, Boolean.FALSE);
            case INTEGER -> new java.util.ArrayList<>(setting.allowedIntegers);
            case FLOAT, DOUBLE -> List.of(
                    setting.minValue,
                    (setting.minValue + setting.maxValue) / 2.0,
                    setting == WatchSettingsCodec.Setting.TAPTIC_TIME_SPEED ? 0.6 : 0.3,
                    setting.maxValue);
            case STRING -> new java.util.ArrayList<>(setting.allowedStrings);
        };
    }

    private static byte[] report(String domain, String key, byte[] value, double timestamp) {
        var field = new PairedSyncCodec.UserDefaultsKey(key, value, true, timestamp);
        var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, domain, List.of(field), false);
        try { return PairedSyncCodec.encode(message); }
        finally { field.destroy(); message.destroy(); }
    }

    private static byte[] reportKeys(String domain, double timestamp, PairedSyncCodec.UserDefaultsKey... keys) {
        List<PairedSyncCodec.UserDefaultsKey> list = List.of(keys);
        var message = new PairedSyncCodec.UserDefaultsMessage(timestamp, domain, list, false);
        try { return PairedSyncCodec.encode(message); }
        finally {
            for (var key : list) key.destroy();
            message.destroy();
        }
    }
    private static byte[] hex(String text) {
        byte[] result = new byte[text.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        return result;
    }
}
