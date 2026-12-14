package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public final class PairedSyncTest {

    // --- PairedSyncCapabilityStateTest ---

    @Test
        public void exactWatchCapabilitySelectsPreferredServiceAfterWireRoundTrip() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            NanoRegistryPropertyCodec.PropertiesChanged original =
                    full(
                            capabilitySet(
                                    PairedSyncCapabilityState
                                            .capabilityUuid()));
            byte[] encoded =
                    NanoRegistryPropertyCodec
                            .encodePropertiesChanged(
                                    original);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertEquals(
                        PairedSyncCapabilityState.Status.PRESENT,
                        state.apply(
                                decoded));
                assertEquals(
                        PairedSyncCodec.PREFERRED_SERVICE,
                        state.requireService());
                byte[] uuid =
                        PairedSyncCapabilityState.capabilityUuid();
                int externalId =
                        (uuid[0] & 0xff) << 24
                                | (uuid[1] & 0xff) << 16
                                | (uuid[2] & 0xff) << 8
                                | uuid[3] & 0xff;
                assertEquals(
                        PairedSyncCapabilityState.CAPABILITY_ID,
                        externalId);
            } finally {
                decoded.destroy();
                original.destroy();
            }
        }

    @Test
        public void validSetWithoutCapabilitySelectsFallbackService() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            NanoRegistryPropertyCodec.PropertiesChanged changed =
                    full(
                            capabilitySet(
                                    uuid(
                                            0x10)));
            try {
                assertEquals(
                        PairedSyncCapabilityState.Status.ABSENT,
                        state.apply(
                                changed));
                assertEquals(
                        PairedSyncCodec.FALLBACK_SERVICE,
                        state.requireService());
            } finally {
                changed.destroy();
            }
        }

    @Test
        public void emptySetSurvivesWireRoundTripAsAbsent() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            NanoRegistryPropertyCodec.PropertiesChanged original =
                    full(
                            capabilitySet());
            byte[] encoded =
                    NanoRegistryPropertyCodec
                            .encodePropertiesChanged(
                                    original);
            NanoRegistryPropertyCodec.PropertiesChanged decoded =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    encoded);
            try {
                assertEquals(
                        PairedSyncCapabilityState.Status.ABSENT,
                        state.apply(
                                decoded));
            } finally {
                decoded.destroy();
                original.destroy();
            }
        }

    @Test
        public void deltaWithoutCapabilitiesPreservesKnownState() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            NanoRegistryPropertyCodec.PropertiesChanged initial =
                    full(
                            capabilitySet(
                                    PairedSyncCapabilityState
                                            .capabilityUuid()));
            NanoRegistryPropertyCodec.PropertiesChanged unrelated =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            false,
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            "productType",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .string(
                                                            "Watch7,5"))),
                            null);
            try {
                state.apply(
                        initial);
                assertEquals(
                        PairedSyncCapabilityState.Status.PRESENT,
                        state.apply(
                                unrelated));
            } finally {
                unrelated.destroy();
                initial.destroy();
            }
        }

    @Test
        public void explicitAbsentValueClearsEarlierSupport() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            NanoRegistryPropertyCodec.PropertiesChanged initial =
                    full(
                            capabilitySet(
                                    PairedSyncCapabilityState
                                            .capabilityUuid()));
            NanoRegistryPropertyCodec.PropertiesChanged removed =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            false,
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            PairedSyncCapabilityState
                                                    .PROPERTY_NAME,
                                            null)),
                            null);
            try {
                state.apply(
                        initial);
                assertEquals(
                        PairedSyncCapabilityState.Status.ABSENT,
                        state.apply(
                                removed));
                assertEquals(
                        PairedSyncCodec.FALLBACK_SERVICE,
                        state.requireService());
            } finally {
                removed.destroy();
                initial.destroy();
            }
        }

    @Test
        public void unknownUsesOrdinaryDefaultsButIncompleteFullSnapshotStillFails() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();
            assertEquals(PairedSyncCodec.FALLBACK_SERVICE, state.requireService());
            assertEquals(PairedSyncCapabilityState.Status.UNKNOWN, state.status());

            NanoRegistryPropertyCodec.PropertiesChanged incomplete =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            true,
                            List.of(
                                    new NanoRegistryPropertyCodec.Property(
                                            "productType",
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .string(
                                                            "Watch7,5"))),
                            null);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> state.apply(
                                incomplete));
                assertEquals(
                        PairedSyncCapabilityState.Status.UNKNOWN,
                        state.status());
            } finally {
                incomplete.destroy();
            }
        }

    @Test
        public void malformedCapabilityShapesAreRejectedWithoutStateMutation() {
            PairedSyncCapabilityState state =
                    new PairedSyncCapabilityState();

            assertRejected(
                    state,
                    full(
                            NanoRegistryPropertyCodec.PropertyValue.array(
                                    List.of(
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .uuid(
                                                            PairedSyncCapabilityState
                                                                    .capabilityUuid())))));
            assertRejected(
                    state,
                    full(
                            NanoRegistryPropertyCodec.PropertyValue.set(
                                    List.of(
                                            NanoRegistryPropertyCodec
                                                    .PropertyValue
                                                    .string(
                                                            "not-a-uuid")))));
            byte[] target =
                    PairedSyncCapabilityState.capabilityUuid();
            assertRejected(
                    state,
                    full(
                            capabilitySet(
                                    target,
                                    target)));

            NanoRegistryPropertyCodec.PropertiesChanged duplicateProperty =
                    new NanoRegistryPropertyCodec.PropertiesChanged(
                            true,
                            List.of(
                                    capabilityProperty(
                                            capabilitySet(
                                                    target)),
                                    capabilityProperty(
                                            capabilitySet(
                                                    target))),
                            null);
            assertRejected(
                    state,
                    duplicateProperty);
        }

    @Test
        public void miniUuidSetWireFlagIsNotAcceptedAsWatchWireShape() {
            byte[] miniSet =
                    new byte[] {
                            0x08, 0x01,
                            0x12, 0x12,
                            0x0a, 0x0c,
                            0x43, 0x61, 0x70, 0x61,
                            0x62, 0x69, 0x6c, 0x69,
                            0x74, 0x69, 0x65, 0x73,
                            0x12, 0x02, 0x60, 0x01
                    };
            NanoRegistryPropertyCodec.PropertiesChanged changed =
                    NanoRegistryPropertyCodec
                            .decodePropertiesChanged(
                                    miniSet);
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> new PairedSyncCapabilityState()
                                .apply(
                                        changed));
            } finally {
                changed.destroy();
            }
        }

    private static void assertRejected(
                PairedSyncCapabilityState state,
                NanoRegistryPropertyCodec.PropertiesChanged changed) {
            try {
                assertThrows(
                        IllegalArgumentException.class,
                        () -> state.apply(
                                changed));
                assertEquals(
                        PairedSyncCapabilityState.Status.UNKNOWN,
                        state.status());
            } finally {
                changed.destroy();
            }
        }

    private static NanoRegistryPropertyCodec.PropertiesChanged full(
                NanoRegistryPropertyCodec.PropertyValue value) {
            return new NanoRegistryPropertyCodec.PropertiesChanged(
                    true,
                    List.of(
                            capabilityProperty(
                                    value)),
                    800000000.5);
        }

    private static NanoRegistryPropertyCodec.Property capabilityProperty(
                NanoRegistryPropertyCodec.PropertyValue value) {
            return new NanoRegistryPropertyCodec.Property(
                    PairedSyncCapabilityState.PROPERTY_NAME,
                    value);
        }

    private static NanoRegistryPropertyCodec.PropertyValue capabilitySet(
                byte[]... uuids) {
            return NanoRegistryPropertyCodec.PropertyValue.set(
                    java.util.Arrays.stream(
                                    uuids)
                            .map(
                                    NanoRegistryPropertyCodec
                                            .PropertyValue::uuid)
                            .toList());
        }

    private static byte[] uuid(
                int seed) {
            byte[] value =
                    new byte[16];
            for (int index = 0;
                    index < value.length;
                    index++) {
                value[index] =
                        (byte) (seed + index);
            }
            return value;
        }

    // --- PairedSyncCodecTest ---

    @Test
        public void beginningHasActivitiesRequiredByNativeRegistryStartGate() {
            PairedSyncCodec.UserDefaultsMessage started = PairedSyncCodec.initialSyncStarted(800000000.5);
            PairedSyncCodec.UserDefaultsMessage decoded = PairedSyncCodec.decode(PairedSyncCodec.encode(started));
            try {
                Map<String, Object> client = BinaryPropertyListCodec.decodeDictionary(
                        find(decoded.keys(), PairedSyncCodec.WATCH_SYNC_CLIENT_STATE_KEY).value());
                assertEquals(0L, client.get("syncSessionType"));
                assertEquals(2L, client.get("syncProgressState"));
                assertEquals(List.of("InitialSync"), client.get("activeActivityLabels"));
                assertEquals(List.of(), client.get("completedActivityLabels"));
                assertFalse(decoded.isInitialSyncCompletion());
            } finally {
                decoded.destroy();
                started.destroy();
            }
        }

    @Test
        public void initialCompletionRoundTripsExactNpsAndBusinessState() {
            PairedSyncCodec.UserDefaultsMessage completion =
                    PairedSyncCodec.initialSyncCompletion(
                            800000000.5);
            byte[] encoded =
                    PairedSyncCodec.encode(
                            completion);
            PairedSyncCodec.UserDefaultsMessage decoded =
                    PairedSyncCodec.decode(
                            encoded);
            List<PairedSyncCodec.UserDefaultsKey> keys =
                    decoded.keys();
            try {
                assertArrayEquals(
                        BridgeTestBytes.hex("09 00 00 40 00 84 d7 c7 41 12 14"),
                        Arrays.copyOf(
                                encoded,
                                11));
                assertEquals(
                        PairedSyncCodec.DOMAIN,
                        decoded.domain);
                assertEquals(
                        800000000.5,
                        decoded.timestamp,
                        0.0);
                assertEquals(
                        2,
                        keys.size());
                assertTrue(
                        completion.isInitialSyncCompletion());
                assertTrue(
                        decoded.isInitialSyncCompletion());

                PairedSyncCodec.UserDefaultsKey watchState =
                        find(
                                keys,
                                PairedSyncCodec.WATCH_SYNC_STATE_KEY);
                PairedSyncCodec.UserDefaultsKey clientState =
                        find(
                                keys,
                                PairedSyncCodec.WATCH_SYNC_CLIENT_STATE_KEY);
                assertNull(
                        watchState.twoWaySync);
                assertNull(
                        watchState.timestamp);
                assertNull(
                        clientState.twoWaySync);
                assertNull(
                        clientState.timestamp);

                byte[] watchValue =
                        watchState.value();
                byte[] clientValue =
                        clientState.value();
                try {
                    assertEquals(
                            Map.of(
                                    "version",
                                    1L,
                                    "syncProgressState",
                                    3L,
                                    "globalProgress",
                                    100L),
                            BinaryPropertyListCodec.decodeDictionary(
                                    watchValue));
                    assertEquals(
                            Map.of(
                                    "version",
                                    1L,
                                    "syncProgressState",
                                    3L,
                                    "syncSessionType",
                                    0L,
                                    "migrationSync",
                                    Boolean.FALSE),
                            BinaryPropertyListCodec.decodeDictionary(
                                    clientValue));
                } finally {
                    wipe(
                            watchValue);
                    wipe(
                            clientValue);
                }
                assertEquals(
                        PairedSyncCodec.PROTOBUF_TYPE_USER_DEFAULTS,
                        decoded.protobufType());
                assertFalse(
                        decoded.response());
            } finally {
                destroy(
                        keys);
                completion.destroy();
                decoded.destroy();
                wipe(
                        encoded);
            }
        }

    @Test
        public void optionalKeyFieldsPreservePresenceAndFixed64WireOrder() {
            byte[] value =
                    BinaryPropertyListCodec.encodeDictionary(
                            Map.of(
                                    "version",
                                    1L));
            PairedSyncCodec.UserDefaultsKey sourceKey =
                    new PairedSyncCodec.UserDefaultsKey(
                            PairedSyncCodec.WATCH_SYNC_STATE_KEY,
                            value,
                            Boolean.TRUE,
                            1.5);
            PairedSyncCodec.UserDefaultsMessage source =
                    new PairedSyncCodec.UserDefaultsMessage(
                            2.0,
                            PairedSyncCodec.DOMAIN,
                            List.of(
                                    sourceKey));
            byte[] encoded =
                    PairedSyncCodec.encode(
                            source);
            PairedSyncCodec.UserDefaultsMessage decoded =
                    PairedSyncCodec.decode(
                            encoded);
            List<PairedSyncCodec.UserDefaultsKey> decodedKeys =
                    decoded.keys();
            try {
                assertEquals(
                        Boolean.TRUE,
                        decodedKeys.get(
                                0).twoWaySync);
                assertEquals(
                        Double.valueOf(
                                1.5),
                        decodedKeys.get(
                                0).timestamp);
                assertFalse(
                        decoded.isInitialSyncCompletion());
            } finally {
                wipe(
                        value);
                sourceKey.destroy();
                source.destroy();
                decoded.destroy();
                destroy(
                        decodedKeys);
                wipe(
                        encoded);
            }
        }

    @Test
        public void envelopeAndMalformedPayloadValidationFailClosed() {
            PairedSyncCodec.UserDefaultsMessage completion =
                    PairedSyncCodec.initialSyncCompletion(
                            1.0);
            byte[] payload =
                    PairedSyncCodec.encode(
                            completion);
            IdsSocketPairCodec.ProtobufMessage valid =
                    envelope(
                            0,
                            false,
                            payload);
            IdsSocketPairCodec.ProtobufMessage response =
                    envelope(
                            0,
                            true,
                            payload);
            IdsSocketPairCodec.ProtobufMessage wrongType =
                    envelope(
                            2,
                            false,
                            payload);
            try {
                PairedSyncCodec.validateEnvelope(
                        valid);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairedSyncCodec.validateEnvelope(
                                response));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairedSyncCodec.validateEnvelope(
                                wrongType));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairedSyncCodec.decode(
                                BridgeTestBytes.hex("09 00")));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> PairedSyncCodec.decode(
                                BridgeTestBytes.hex("12 14 63 6f 6d")));
                assertTrue(
                        PairedSyncCodec.isService(
                                PairedSyncCodec.PREFERRED_SERVICE));
                assertTrue(
                        PairedSyncCodec.isService(
                                PairedSyncCodec.FALLBACK_SERVICE));
                assertFalse(
                        PairedSyncCodec.isService(
                                "unknown"));
            } finally {
                valid.destroy();
                response.destroy();
                wrongType.destroy();
                completion.destroy();
                wipe(
                        payload);
            }
        }

    private static PairedSyncCodec.UserDefaultsKey find(
                List<PairedSyncCodec.UserDefaultsKey> keys,
                String name) {
            for (PairedSyncCodec.UserDefaultsKey key :
                    keys) {
                if (name.equals(
                        key.key)) {
                    return key;
                }
            }
            throw new AssertionError(
                    "Missing PairedSync key "
                            + name);
        }

    private static IdsSocketPairCodec.ProtobufMessage envelope(
                int type,
                boolean response,
                byte[] payload) {
            return new IdsSocketPairCodec.ProtobufMessage(
                    1,
                    2,
                    IdsSocketPairCodec.FLAG_HAS_TOPIC,
                    null,
                    "10000000-0000-4000-8000-000000000001",
                    PairedSyncCodec.PREFERRED_SERVICE,
                    type,
                    response,
                    payload,
                    null);
        }

    private static void destroy(
                List<PairedSyncCodec.UserDefaultsKey> keys) {
            for (PairedSyncCodec.UserDefaultsKey key :
                    keys) {
                key.destroy();
            }
        }

    private static void wipe(
                byte[] value) {
            if (value != null) {
                Arrays.fill(
                        value,
                        (byte) 0);
            }
        }

    // --- PairedSyncPeerProgressTest ---

    @Test public void separatePeerUpdatesAreRequiredBeforeCompletion() {
            var progress = new PairedSyncPeerProgress();
            accept(progress, 10, PairedSyncCodec.WATCH_SYNC_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", 3L, "globalProgress", 100L));
            assertFalse(progress.complete());
            accept(progress, 11, PairedSyncCodec.WATCH_SYNC_CLIENT_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", 3L));
            assertTrue(progress.complete());
        }

    @Test public void staleCompletionCannotReplaceNewerIncompleteState() {
            var progress = new PairedSyncPeerProgress();
            accept(progress, 20, PairedSyncCodec.WATCH_SYNC_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", 2L, "globalProgress", 80L));
            accept(progress, 10, PairedSyncCodec.WATCH_SYNC_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", 3L, "globalProgress", 100L));
            accept(progress, 21, PairedSyncCodec.WATCH_SYNC_CLIENT_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", 3L));
            assertFalse(progress.complete());
        }

    @Test public void nonIntegerOrUnknownVersionStateDoesNotConfirmCompletion() {
            var progress = new PairedSyncPeerProgress();
            accept(progress, 10, PairedSyncCodec.WATCH_SYNC_STATE_KEY,
                    Map.of("version", 1L, "syncProgressState", "3.5", "globalProgress", 100L));
            accept(progress, 11, PairedSyncCodec.WATCH_SYNC_CLIENT_STATE_KEY,
                    Map.of("version", 2L, "syncProgressState", 3L));
            assertFalse(progress.complete());
        }

    @Test public void deletingPeerStateClearsEarlierCompletion() {
            var progress = new PairedSyncPeerProgress();
            var complete = PairedSyncCodec.initialSyncCompletion(10);
            try { progress.accept(complete); } finally { complete.destroy(); }
            assertTrue(progress.complete());
            var key = new PairedSyncCodec.UserDefaultsKey(PairedSyncCodec.WATCH_SYNC_STATE_KEY, null, true, 11.0);
            var removed = new PairedSyncCodec.UserDefaultsMessage(11, PairedSyncCodec.DOMAIN, List.of(key));
            try { progress.accept(removed); } finally { removed.destroy(); key.destroy(); }
            assertFalse(progress.complete());
        }

    private static void accept(PairedSyncPeerProgress progress, double time, String name,
                Map<String, Object> value) {
            byte[] bytes = BinaryPropertyListCodec.encodeDictionary(value);
            var key = new PairedSyncCodec.UserDefaultsKey(name, bytes, true, time);
            var message = new PairedSyncCodec.UserDefaultsMessage(time, PairedSyncCodec.DOMAIN, List.of(key));
            try { progress.accept(message); }
            finally { message.destroy(); key.destroy(); java.util.Arrays.fill(bytes, (byte) 0); }
        }

    // --- PairedSyncPreferenceStoreTest ---

    @Test
        public void newerKeyReplacesOlderAndSurvivesReload() throws Exception {
            java.io.File dir = Files.createTempDirectory("paired-sync").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                PairedSyncPreferenceStore.Result first = PairedSyncPreferenceStore.merge(message(
                        "com.apple.Carousel", "activeFace", new byte[] {1, 2}, 10.0));
                assertEquals(1, first.accepted);
                assertEquals(1, first.entries);
                PairedSyncPreferenceStore.merge(message(
                        "com.apple.Carousel", "activeFace", new byte[] {9}, 4.0));
                assertEquals(2, PairedSyncPreferenceStore.valueLengthForTesting(
                        "com.apple.Carousel", "activeFace"));
                PairedSyncPreferenceStore.Result replaced = PairedSyncPreferenceStore.merge(message(
                        "com.apple.Carousel", "activeFace", new byte[] {3, 4, 5}, 11.0));
                assertEquals(1, replaced.accepted);
                assertEquals(3, PairedSyncPreferenceStore.valueLengthForTesting(
                        "com.apple.Carousel", "activeFace"));

                PairedSyncPreferenceStore.setStoreFileForTesting(file);
                PairedSyncPreferenceStore.Result reloaded = PairedSyncPreferenceStore.merge(message(
                        "com.apple.NanoControlCenter", "buttonOrder", new byte[] {7}, 12.0));
                assertEquals(2, reloaded.entries);
                assertEquals(2, reloaded.domainCount);
                assertEquals(3, PairedSyncPreferenceStore.valueLengthForTesting(
                        "com.apple.Carousel", "activeFace"));
            } finally {
                PairedSyncPreferenceStore.setStoreFileForTesting(null);
            }
        }

    @Test
        public void twoWayPayloadOmitsOneWayKeysAndRoundTrips() throws Exception {
            java.io.File dir = Files.createTempDirectory("paired-sync-mirror").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                PairedSyncPreferenceStore.merge(message(
                        "com.apple.Carousel", "oneWay", new byte[] {1}, 3.0));
                PairedSyncPreferenceStore.merge(new PairedSyncCodec.UserDefaultsMessage(
                        8.0,
                        "com.apple.Accessibility",
                        List.of(new PairedSyncCodec.UserDefaultsKey(
                                "ZoomTouchEnabled", new byte[] {9, 8}, Boolean.TRUE, 8.0)),
                        false));
                List<byte[]> payloads = PairedSyncPreferenceStore.twoWayPayloads();
                assertEquals(1, payloads.size());
                PairedSyncCodec.UserDefaultsMessage decoded =
                        PairedSyncCodec.decodeInbound(payloads.get(0));
                try {
                    assertEquals("com.apple.Accessibility", decoded.domain);
                    assertEquals(1, decoded.keys().size());
                    PairedSyncCodec.UserDefaultsKey key = decoded.keys().get(0);
                    assertEquals("ZoomTouchEnabled", key.key);
                    assertArrayEquals(new byte[] {9, 8}, key.value());
                    assertEquals(Boolean.TRUE, key.twoWaySync);
                } finally {
                    decoded.destroy();
                    for (byte[] payload : payloads) {
                        java.util.Arrays.fill(payload, (byte) 0);
                    }
                }
                assertTrue(PairedSyncCodec.isInboundUserDefaults(2));
            } finally {
                PairedSyncPreferenceStore.setStoreFileForTesting(null);
            }
        }

    @Test public void globalColorFavoritesNeverReplayButOtherTwoWayKeysRemain() throws Exception {
            java.io.File dir = Files.createTempDirectory("unscoped-colors").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                var colors = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY,
                        BinaryPropertyListCodec.encodeStringArray(List.of("unknown.otherPair")), true, 10.0);
                var other = new PairedSyncCodec.UserDefaultsKey("unrelatedSetting", new byte[]{9}, true, 11.0);
                var message = new PairedSyncCodec.UserDefaultsMessage(11.0, PigmentPreferenceCodec.DOMAIN, List.of(colors, other), false);
                try { PairedSyncPreferenceStore.merge(message); }
                finally { colors.destroy(); other.destroy(); message.destroy(); }
                // The historical bytes are retained; exclusion applies to outbound planning.
                PairedSyncPreferenceStore.setStoreFileForTesting(file);
                List<byte[]> payloads = PairedSyncPreferenceStore.twoWayPayloads();
                assertEquals(1, payloads.size());
                var decoded = PairedSyncCodec.decodeInbound(payloads.get(0)); var keys = decoded.keys();
                try {
                    assertEquals(PigmentPreferenceCodec.DOMAIN, decoded.domain);
                    assertEquals(1, keys.size()); assertEquals("unrelatedSetting", keys.get(0).key);
                    assertEquals(11.0, keys.get(0).timestamp, 0); assertArrayEquals(new byte[]{9}, keys.get(0).value());
                } finally { decoded.destroy(); keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy); payloads.forEach(p -> java.util.Arrays.fill(p, (byte) 0)); }
            } finally { PairedSyncPreferenceStore.setStoreFileForTesting(null); Files.deleteIfExists(file.toPath()); Files.deleteIfExists(dir.toPath()); }
        }

    @Test public void aColorOnlyGlobalDomainProducesNoAutomaticOutboundPacket() throws Exception {
            java.io.File dir = Files.createTempDirectory("unscoped-color-only").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                var key = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY,
                        BinaryPropertyListCodec.encodeStringArray(List.of("unknown.otherPair")), true, 10.0);
                var message = new PairedSyncCodec.UserDefaultsMessage(10.0, PigmentPreferenceCodec.DOMAIN, List.of(key), false);
                try { PairedSyncPreferenceStore.merge(message); }
                finally { key.destroy(); message.destroy(); }
                assertTrue(PairedSyncPreferenceStore.twoWayPayloads().isEmpty());
            } finally { PairedSyncPreferenceStore.setStoreFileForTesting(null); Files.deleteIfExists(file.toPath()); Files.deleteIfExists(dir.toPath()); }
        }

    @Test public void automaticSelectionsNeverReplayAfterReloadAndUnrelatedDomainsRemain() throws Exception {
            java.io.File dir = Files.createTempDirectory("unscoped-auto-colors").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                var automatic = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                        BinaryPropertyListCodec.encodeStringArray(List.of("unknown.previousPair")), true, 90.0);
                var other = new PairedSyncCodec.UserDefaultsKey("unrelatedSetting", new byte[]{7}, true, 12.0);
                var message = new PairedSyncCodec.UserDefaultsMessage(90.0, PigmentPreferenceCodec.DOMAIN,
                        List.of(automatic, other), false);
                try { PairedSyncPreferenceStore.merge(message); }
                finally { automatic.destroy(); other.destroy(); message.destroy(); }
                var foreign = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                        new byte[]{8}, true, 13.0);
                var foreignMessage = new PairedSyncCodec.UserDefaultsMessage(13.0, "com.apple.other", List.of(foreign), false);
                try { PairedSyncPreferenceStore.merge(foreignMessage); }
                finally { foreign.destroy(); foreignMessage.destroy(); }
                PairedSyncPreferenceStore.setStoreFileForTesting(file);
                List<byte[]> payloads = PairedSyncPreferenceStore.twoWayPayloads();
                try {
                    assertTrue(PairedSyncPreferenceStore.valueLengthForTesting(
                            PigmentPreferenceCodec.DOMAIN, PigmentPreferenceCodec.AUTO_KEY) > 0);
                    assertEquals(2, payloads.size());
                    for (byte[] payload : payloads) {
                        var decoded = PairedSyncCodec.decodeInbound(payload); var keys = decoded.keys();
                        try {
                            assertEquals(1, keys.size());
                            if (PigmentPreferenceCodec.DOMAIN.equals(decoded.domain)) {
                                assertEquals("unrelatedSetting", keys.get(0).key);
                                assertEquals(12.0, decoded.timestamp, 0);
                            } else {
                                assertEquals("com.apple.other", decoded.domain);
                                assertEquals(PigmentPreferenceCodec.AUTO_KEY, keys.get(0).key);
                                assertEquals(13.0, decoded.timestamp, 0);
                            }
                        } finally { decoded.destroy(); keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy); }
                    }
                } finally { payloads.forEach(p -> java.util.Arrays.fill(p, (byte) 0)); }
            } finally { PairedSyncPreferenceStore.setStoreFileForTesting(null); Files.deleteIfExists(file.toPath()); Files.deleteIfExists(dir.toPath()); }
        }

    @Test public void automaticOnlyGlobalDomainCannotProduceAnOutboundPacket() throws Exception {
            java.io.File dir = Files.createTempDirectory("unscoped-auto-only").toFile();
            java.io.File file = new java.io.File(dir, "prefs.v1");
            PairedSyncPreferenceStore.setStoreFileForTesting(file);
            try {
                var key = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                        BinaryPropertyListCodec.encodeStringArray(List.of("unknown.previousPair")), true, 90.0);
                var message = new PairedSyncCodec.UserDefaultsMessage(90.0, PigmentPreferenceCodec.DOMAIN, List.of(key), false);
                try { PairedSyncPreferenceStore.merge(message); }
                finally { key.destroy(); message.destroy(); }
                PairedSyncPreferenceStore.setStoreFileForTesting(file);
                assertTrue(PairedSyncPreferenceStore.twoWayPayloads().isEmpty());
            } finally { PairedSyncPreferenceStore.setStoreFileForTesting(null); Files.deleteIfExists(file.toPath()); Files.deleteIfExists(dir.toPath()); }
        }

    private static PairedSyncCodec.UserDefaultsMessage message(
                String domain, String key, byte[] value, double timestamp) {
            return new PairedSyncCodec.UserDefaultsMessage(
                    timestamp,
                    domain,
                    List.of(new PairedSyncCodec.UserDefaultsKey(key, value, null, timestamp)),
                    false);
        }

    // --- PairedSyncResourceStoreTest ---

    private static final String WRAPPED =
                "011f8b0800e81dc26a02ff8d8ebb4a04311885ff99f5b2de20e013a8205884ccde675b3b41b050"
                        + "b00cc9e41f0dcc8d3fd9c13c840f64e53358580ab6828d8860e9652b9bc1af39c5f9381cdd14"
                        + "d6f924798ce2decaeada7a7f6b5bb27d6b1c2fd13975859cd0d50bca907b5295cb91b8515e49"
                        + "76d42de14d6329fcb828d961b75ba257ff1af5b55705d7c1a3936cafdb5d50717c6d0fee3fe19"
                        + "7878dcd0b1f1a643d164b76295a45a2acb52d509c5a4d8a8238315879ebc339526b337422ff6e"
                        + "9d4892c160381c8df8783c99f0e97436e3693a9f73a5b4ce326310f35cb448ced615f46117523"
                        + "0700b77f004cff002aff006eff0b17c1147cb841df84374f6054a9eac3e89010000";

    @Test
        public void wrappedPlistIsSavedUnderTheResourceFileName() throws Exception {
            java.io.File dir = Files.createTempDirectory("resource-unwrap").toFile();
            PairedSyncResourceStore.setDirectoryForTesting(dir);
            try {
                byte[] wrapped = BridgeTestBytes.hex(WRAPPED);
                IdsSocketPairCodec.DataMessage message = new IdsSocketPairCodec.DataMessage(
                        IdsSocketPairCodec.COMMAND_RESOURCE_TRANSFER,
                        1,
                        1,
                        0,
                        null,
                        "00112233-4455-6677-8899-aabbccddeeff",
                        null,
                        wrapped,
                        null);
                try {
                    PairedSyncResourceStore.Result stored = PairedSyncResourceStore.append(message);
                    assertEquals("native/00112233-4455-6677-8899-aabbccddeeff-version", stored.savedName);
                    assertArrayEquals("hi".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                            Files.readAllBytes(dir.toPath().resolve(stored.savedName)));
                } finally {
                    message.destroy();
                }
            } finally {
                PairedSyncResourceStore.setDirectoryForTesting(null);
            }
        }
}
