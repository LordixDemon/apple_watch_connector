package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.FACE;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.NEW_FACE;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.NOW;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.PHONE;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.SESSION;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.WATCH;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.header;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.reply;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class NativeFaceAndComplicationTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    // --- NativeComplicationCatalogTest ---

    @Test
    public void nativeActivityAndNullCatalogsRoundtripWithoutDiscardingTheirConfiguredData() throws Exception {
        for (String kind : List.of("activity", "null")) {
            String prefix = "clockface-399-" + kind + "-descriptor";
            byte[] bytes = BridgeTestResources.readBytes(prefix + ".bplist");
            Object expected = BoundedJson.decode(BridgeTestResources.readBytes(prefix + ".json"), 4096);
            try (var message = new NtkSyncMessageCodec.Message(10, null, bytes, null, 0,
                    "research.only.extension", "BundleComplications", null, null, 0, 0, 0)) {
                var row = (Map<?, ?>) NativeComplicationCatalog.project(message).get("research-only-descriptor");
                // JSON parser represents numbers as Double; keyed archives use
                // NSNumber integers. Compare JSON values without changing strings.
                assertEquals(expected, jsonNumbers(row.get("bundleDescriptor")));
                var collection = ClockFaceDeltaTest.baseline();
                collection.apply(message);
                assertTrue(collection.complete());
                assertTrue(collection.complicationCatalogComplete);
                var restored = ClockFaceCollection.decode((Map<?, ?>) AppleBinaryPropertyList.decode(
                        AppleBinaryPropertyList.encode(collection.encode())));
                assertEquals(collection.complicationCatalog, restored.complicationCatalog);
                var observation = ClockFaceObservationCodec.fromCollection(UUID.randomUUID(), UUID.randomUUID(), restored);
                var throughHal = ClockFaceObservationCodec.decode(ClockFaceObservationCodec.encode(observation));
                assertEquals(restored.complicationCatalog, throughHal.complicationCatalog());
                assertTrue(throughHal.complete());
                assertTrue(throughHal.complicationCatalogComplete());
            }
        }
    }

    private static Object jsonNumbers(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(key, jsonNumbers(item)));
            return result;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(NativeFaceAndComplicationTest::jsonNumbers).toList();
        }
        return value;
    }

    @Test
    public void nativeLegacyDescriptorPreservesItsConfigurationWithoutClaimingProviderIdentity() throws Exception {
        byte[] bytes = BridgeTestResources.readBytes("clockface-398-bundle-descriptor.bplist");
        try (var message = new NtkSyncMessageCodec.Message(10, null, bytes, null, 0,
                "research.only.extension", "BundleComplications", null, null, 0, 0, 0)) {
            var row = (Map<?, ?>) NativeComplicationCatalog.project(message).get("research-only-descriptor");
            assertEquals("Research only", row.get("name"));
            assertEquals(List.of(8L, 9L), row.get("families"));
            assertFalse(row.containsKey("descriptor"));
            assertFalse(row.containsKey("app"));
            assertEquals(Map.of("identifier", "research-only-descriptor", "displayName", "Research only",
                    "supportedFamilies", List.of(8L, 9L), "locale", "ru_UA",
                    "userInfo", Map.of("choice", "sample", "count", 7L)), row.get("bundleDescriptor"));
            var collection = new ClockFaceCollection();
            collection.apply(message);
            var restored = ClockFaceCollection.decode((Map<?, ?>) AppleBinaryPropertyList.decode(
                    AppleBinaryPropertyList.encode(collection.encode())));
            assertEquals(collection.complicationCatalog, restored.complicationCatalog);
        }
    }

    @Test
    public void allCapturedDescriptorInventoriesDecodeWithoutInventingClasses() throws Exception {
        var failures = new ArrayList<String>();
        for (String folder : List.of("clockface-355-session", "clockface-355-descriptors")) {
            for (Path file : BridgeTestResources.listDirectory(folder)) {
                try (var frame = ClockFaceSyncFrame.parse(Files.readAllBytes(file))) {
                    for (byte[] change : frame.changes) {
                        try (var message = ClockFaceSyncFrame.decodeChange(change)) {
                            if (message.type() == 10) {
                                try {
                                    NativeComplicationCatalog.project(message);
                                } catch (IllegalArgumentException unsupported) {
                                    failures.add(file.getFileName() + " " + message.complicationClientId() + " " + unsupported.getMessage());
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), failures);
    }

    @Test
    public void actualWeatherInventoryRetainsNamesFamiliesAndNativeWidgetIdentity() throws Exception {
        byte[] bytes = BridgeTestResources.readBytes("clockface-352-descriptors.bin");
        try (var frame = ClockFaceSyncFrame.parse(bytes);
             var message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(10, message.type());
            var entries = NativeComplicationCatalog.project(message);
            assertEquals(8, entries.size());
            var wind = (Map<?, ?>) entries.get("widget-com.apple.weather.watchapp.widgets-com.apple.weather.widget.wind");
            assertNotNull(wind);
            assertTrue(((List<?>) wind.get("families")).contains(10L));
            assertEquals("com.apple.weather.watchapp", wind.get("app"));
            assertEquals("com.apple.weather.widget.wind", ((Map<?, ?>) wind.get("descriptor")).get("kind"));
            var collection = new ClockFaceCollection();
            collection.apply(message);
            assertEquals(entries, collection.complicationCatalog.get("WidgetComplications:com.apple.weather.watchapp"));
            var restored = ClockFaceCollection.decode((Map<?, ?>) AppleBinaryPropertyList.decode(AppleBinaryPropertyList.encode(collection.encode())));
            assertEquals(collection.complicationCatalog, restored.complicationCatalog);
        }
    }

    @Test
    public void corruptOptionalCatalogNeverDestroysCommittedFaceFacts() throws Exception {
        var collection = ClockFaceDeltaTest.baseline();
        var configurations = new LinkedHashMap<>(collection.configurations);
        try (var message = new NtkSyncMessageCodec.Message(10, null, new byte[]{1, 2}, null, 0,
                "app", "WidgetComplications", null, null, 0, 0, 0)) {
            collection.apply(message);
        }
        assertFalse(collection.complicationCatalogComplete);
        assertTrue(collection.complete());
        assertEquals(configurations.keySet(), collection.configurations.keySet());
        assertThrows(IllegalArgumentException.class, () -> NativeComplicationCatalog.validate(Map.of("invalid", "not a descriptor")));
    }

    // --- NativeComplicationPresentationTest ---

    @Test
    public void optionalLabelsCannotMakeACompleteCatalogUnavailableAtItsSizeLimit() {
        Map<String, Object> row = new LinkedHashMap<>(Map.of(
                "identifier", "timer", "families", List.of(8L), "descriptor", Map.of("kind", "timer"), "padding", ""));
        Map<String, Object> catalog = Map.of("WidgetComplications:timer", Map.of("timer", row));
        int padding = NativeComplicationCatalog.MAX_BYTES - AppleBinaryPropertyList.encode(catalog).length - 16;
        row.put("padding", "x".repeat(padding));
        padding -= AppleBinaryPropertyList.encode(catalog).length - NativeComplicationCatalog.MAX_BYTES + 16;
        row.put("padding", "x".repeat(padding));
        NativeComplicationCatalog.validate(catalog);
        byte[] config = "{\"complications\":{\"bottom left\":{\"descriptor\":{\"kind\":\"timer\"}}}}"
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(catalog, NativeComplicationCatalog.forObservation(catalog,
                Map.of("11111111-1111-1111-1111-111111111111", config)));
    }

    @Test
    public void actualTimerVariantMatchesRearchivedFaceWithoutMutatingNativeConfiguration() throws Exception {
        byte[] bytes = BridgeTestResources.readBytes("clockface-390-normalization/timer-five-min.json");
        Map<?, ?> fixture = (Map<?, ?>) BoundedJson.decode(bytes, 131072);
        Map<?, ?> config = (Map<?, ?>) fixture.get("configuration");
        Map<String, Object> row = new LinkedHashMap<>();
        ((Map<?, ?>) fixture.get("row")).forEach((k, v) -> row.put((String) k, v));
        row.put("families", ((List<?>) row.get("families")).stream().map(v -> ((Number) v).longValue()).toList());
        Map<?, ?> slot = (Map<?, ?>) ((Map<?, ?>) config.get("complications")).get("bottom left");
        assertNotEquals(slot.get("descriptor"), row.get("descriptor"));
        assertTrue(NativeFaceConfigurationEquality.same(Map.of("descriptor", slot.get("descriptor")),
                Map.of("descriptor", row.get("descriptor"))));
        String text = new String(bytes, StandardCharsets.UTF_8);
        byte[] original = text.substring(text.indexOf('{', text.indexOf("\"configuration\"")),
                text.indexOf(",\n  \"row\":")).getBytes(StandardCharsets.UTF_8);
        byte[] before = original.clone();
        assertEquals(config, BoundedJson.decode(original, 131072));
        String face = "11111111-1111-1111-1111-111111111111";
        Map<String, Object> catalog = Map.of("WidgetComplications:timer", Map.of("5min", row));
        var display = NativeComplicationCatalog.forObservation(catalog, Map.of(face, original));
        Map<?, ?> annotated = (Map<?, ?>) ((Map<?, ?>) display.get("WidgetComplications:timer")).get("5min");
        assertEquals(List.of(face + ":bottom left"), annotated.get("observedSlots"));
        assertEquals("5 min", annotated.get("name"));
        assertFalse(row.containsKey("observedSlots"));
        assertArrayEquals(before, original);
    }

    // --- NativeFaceConfigurationEqualityTest ---

    private byte[] normalizationFixture(String name) throws IOException {
        return BridgeTestResources.readBytes("clockface-390-normalization/" + name + ".watchface");
    }

    @Test
    public void realWatchCopyRearchivesTheSameTimerIntentWithoutChangingItsMeaning() throws Exception {
        byte[] original = NtkFacePayloadCodec.configurationFromZip(normalizationFixture("original"));
        byte[] copy = NtkFacePayloadCodec.configurationFromZip(normalizationFixture("copy"));
        Object left = BoundedJson.decode(original, 131072);
        Object right = BoundedJson.decode(copy, 131072);
        assertNotEquals(left, right);
        assertTrue(NativeFaceConfigurationEquality.same(left, right));
        assertTrue(NativeFaceConfigurationEquality.same(right, left));
        var base = ClockFaceDeltaTest.baseline();
        base.configurations.put(FACE, original);
        base.archives.put(FACE, normalizationFixture("original"));
        try (var plan = ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE)) {
            var observed = ClockFaceDeltaTest.apply(plan, base, NOW + 1);
            observed.configurations.put(NEW_FACE, copy);
            assertTrue(plan.matches(observed));
            observed.configurations.put(NEW_FACE, new String(copy, StandardCharsets.UTF_8)
                    .replace("leghorn.hero-2", "leghorn.hero-1").getBytes(StandardCharsets.UTF_8));
            assertFalse(plan.matches(observed));
        }
    }

    @Test
    public void semanticEqualityNeverIgnoresIntentValuesClassesUnknownFieldsOrInvalidArchives() {
        Object one = Map.of("descriptor", Map.of("intent", intentArchive("TimerIntent", "60", false)));
        Object reordered = Map.of("descriptor", Map.of("intent", intentArchive("TimerIntent", "60", true)));
        assertTrue(NativeFaceConfigurationEquality.same(one, reordered));
        assertFalse(NativeFaceConfigurationEquality.same(one,
                Map.of("descriptor", Map.of("intent", intentArchive("TimerIntent", "120", true)))));
        assertFalse(NativeFaceConfigurationEquality.same(one,
                Map.of("descriptor", Map.of("intent", intentArchive("OtherIntent", "60", true)))));
        assertFalse(NativeFaceConfigurationEquality.same(one, Map.of("descriptor", Map.of("intent", "@@@"))));
        assertFalse(NativeFaceConfigurationEquality.same(one, Map.of("descriptor", Map.of("intent", "AA=="))));
        assertFalse(NativeFaceConfigurationEquality.same(one, Map.of("descriptor", Map.of("intent", intentArchive("TimerIntent", "60", true), "unknown", 1))));
    }

    private String intentArchive(String type, String duration, boolean reversed) {
        var root = Map.of("$class", new AppleBinaryPropertyList.Uid(2), "duration", new AppleBinaryPropertyList.Uid(3));
        List<Object> objects = reversed
                ? List.of("$null", duration, Map.of("$classname", type), Map.of("$class", new AppleBinaryPropertyList.Uid(2), "duration", new AppleBinaryPropertyList.Uid(1)))
                : List.of("$null", root, Map.of("$classname", type), duration);
        return Base64.getEncoder().encodeToString(AppleBinaryPropertyList.encode(Map.of("$archiver", "NSKeyedArchiver", "$version", 100000L,
                "$top", Map.of("root", new AppleBinaryPropertyList.Uid(reversed ? 3 : 1)), "$objects", objects)));
    }

    // --- NativeFaceLargePackageTest ---

    private byte[] largeArchive(byte[] configuration) throws Exception {
        byte[] photo = new byte[1024 * 1024];
        new Random(42).nextBytes(photo);
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("face.json"));
            zip.write(configuration);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Resources/photo.jpg"));
            zip.write(photo);
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    @Test
    public void largeTransactionCorrelatesEveryBatchAndWaitsForActualWatchReadback() throws Exception {
        var baseline = ClockFaceDeltaTest.baseline();
        byte[] zip = largeArchive(baseline.configurations.get(FACE));
        try (var plan = ClockFaceDeltaPlan.add(baseline, NEW_FACE, zip);
             var session = new ClockFaceDeltaSession(UUID.randomUUID(), UUID.randomUUID(), WATCH, SESSION, plan, 0)) {
            assertTrue(plan.batchCount() > 1);
            session.prepare(header(PHONE, 1), 1);
            UUID request = UUID.randomUUID();
            session.sent(request, 2);
            assertTrue(session.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 0, request,
                    reply(0x66, SESSION, WATCH, true, false, false, 0), NOW, 3));
            var rebuilt = new ByteArrayOutputStream();
            UUID load = null;
            int part = 0;
            for (int index = 0; index < plan.batchCount(); index++) {
                byte[] packet = session.prepare(header(PHONE, index + 2), 4 + index * 3);
                ClockFaceDeltaProtocol.validateRequest(packet);
                try (var frame = ClockFaceSyncFrame.parse(packet)) {
                    assertEquals(index, frame.batchIndex);
                    for (byte[] change : frame.changes) {
                        try (var message = ClockFaceSyncFrame.decodeChange(change)) {
                            if (message.type() != 0) {
                                continue;
                            }
                            assertTrue(message.multipart());
                            assertEquals(part++, message.partNumber());
                            if (load == null) {
                                load = message.wideLoadId();
                            } else {
                                assertEquals(load, message.wideLoadId());
                            }
                            rebuilt.write(message.payload());
                        }
                    }
                }
                request = UUID.randomUUID();
                session.sent(request, 5 + index * 3);
                assertFalse(session.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 0, request,
                        reply(0x67, SESSION, WATCH, true, false, false, index + 1), NOW, 6 + index * 3));
                assertTrue(session.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 0, request,
                        reply(0x67, SESSION, WATCH, true, false, false, index), NOW, 6 + index * 3));
            }
            assertArrayEquals(zip, rebuilt.toByteArray());
            assertEquals(ClockFaceDeltaSession.Stage.END_READY, session.stage());
            session.prepare(header(PHONE, 100), 100);
            request = UUID.randomUUID();
            session.sent(request, 101);
            assertTrue(session.response(IdsApplicationRoute.CLOCKFACE_SYNC_SERVICE, 0, request,
                    reply(0x69, SESSION, WATCH, true, false, false, 0), NOW + 1, 102));
            assertEquals(ClockFaceDeltaSession.Stage.READBACK_WAIT, session.stage());
            assertFalse(session.terminal());
        }
    }

    @Test
    public void nativeMultipartReceiverPersistsLargePackageWithoutPuttingPhotoBytesInState() throws Exception {
        var root = temporary.newFolder().toPath();
        String pair = UUID.randomUUID().toString();
        var receiver = new ClockFaceSyncReceiver(root.resolve("journal"), root.resolve("state"), pair);
        byte[] zip = largeArchive(ClockFaceDeltaTest.baseline().configurations.get(FACE));
        receiver.accept(ClockFaceDeltaProtocol.start(header(PHONE, 1), SESSION), NOW);
        int index = 0;
        for (byte[] part : NtkFaceChangeEncoder.addArchiveParts(NEW_FACE, zip)) {
            receiver.accept(ClockFaceDeltaProtocol.batch(header(PHONE, index + 2), SESSION, index, List.of(part)), NOW + index + 1);
            index++;
        }
        receiver.accept(ClockFaceDeltaProtocol.batch(header(PHONE, 100), SESSION, index,
                List.of(NtkFaceChangeEncoder.order(List.of(NEW_FACE)), NtkFaceChangeEncoder.select(NEW_FACE))), NOW + 100);
        assertTrue(receiver.snapshot().configurations.isEmpty());
        receiver.accept(ClockFaceDeltaProtocol.end(header(PHONE, 101), SESSION), NOW + 101);
        var saved = new ClockFaceSyncReceiver(root.resolve("journal"), root.resolve("state"), pair).snapshot();
        assertArrayEquals(zip, saved.nativePackage(NEW_FACE));
        assertTrue(saved.archives.isEmpty());
        assertEquals(NativeFacePackageStore.hash(zip), saved.packageDigests.get(NEW_FACE));
        assertTrue(AppleBinaryPropertyList.encode(saved.encode()).length < 4096);
        var observation = ClockFaceObservationCodec.fromCollection(UUID.fromString(pair), UUID.randomUUID(), saved);
        assertTrue(ClockFaceObservationCodec.encode(observation).length < 4096);
        assertEquals(NativeFacePackageStore.hash(zip), ClockFaceObservationCodec.decode(
                ClockFaceObservationCodec.encode(observation)).faces().get(0).packageDigest());
    }

    @Test
    public void stagedImportsVerifyHashDeleteConsumedFileAndRejectSymbolicLinks() throws Exception {
        var root = temporary.newFolder().toPath();
        String upload = UUID.randomUUID().toString();
        byte[] zip = largeArchive(ClockFaceDeltaTest.baseline().configurations.get(FACE));
        String command = ClockFaceDeltaCommand.ADD_FILE + NEW_FACE + ":" + upload + ":" + NativeFacePackageStore.hash(zip);
        Path path = root.resolve(upload + ".watchface");
        Files.write(path, zip);
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        try (var plan = ClockFaceDeltaCommand.parse(command).plan(ClockFaceDeltaTest.baseline(), root)) {
            assertTrue(plan.batchCount() > 1);
            assertFalse(Files.exists(path));
        }
        zip[zip.length - 1] ^= 1;
        Files.write(path, zip);
        assertThrows(IOException.class, () -> ClockFaceDeltaCommand.parse(command).plan(ClockFaceDeltaTest.baseline(), root));
        Path blob = root.resolve(NativeFacePackageStore.hash(zip) + ".watchface");
        Files.createSymbolicLink(blob, path);
        assertThrows(IOException.class, () -> new NativeFacePackageStore(root).save(zip));
    }

    // --- NativeFaceManagementTest ---

    private static byte[] faceArchive(byte[] config, String name, byte[] resource) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("face.json"));
            zip.write(config);
            zip.closeEntry();
            if (name != null) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(resource);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    public void commandsValidateEveryMutationAndCannotSmuggleMalformedOrArbitraryPackets() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        String encoded = Base64.getEncoder().encodeToString(base.configurations.get(FACE));
        for (String command : List.of(ClockFaceDeltaCommand.REMOVE + FACE,
                ClockFaceDeltaCommand.REORDER + FACE, ClockFaceDeltaCommand.UPDATE + FACE + ":" + encoded,
                ClockFaceDeltaCommand.ADD + NEW_FACE + ":" + Base64.getEncoder().encodeToString(base.archives.get(FACE)))) {
            assertTrue(OperationalCommandPolicy.isAllowed(command));
            assertTrue(ClockFaceDeltaCommand.matches(command));
        }
        for (String command : List.of(ClockFaceDeltaCommand.REORDER + FACE + "," + FACE,
                ClockFaceDeltaCommand.UPDATE + FACE + ":e30=", ClockFaceDeltaCommand.UPDATE + FACE + ":@@@",
                ClockFaceDeltaCommand.ADD + FACE + ":" + encoded, ClockFaceDeltaCommand.REMOVE + FACE + "\nPING_WATCH")) {
            assertFalse(command, OperationalCommandPolicy.isAllowed(command));
        }
        try (var plan = ClockFaceDeltaCommand.parse(ClockFaceDeltaCommand.ADD + NEW_FACE + ":"
                + Base64.getEncoder().encodeToString(base.archives.get(FACE))).plan(base)) {
            assertTrue(plan.matches(ClockFaceDeltaTest.apply(plan, base, NOW + 1)));
        }
    }

    @Test
    public void addingAndDuplicatingAnyObservedBundlePreservesResourcesAndOpaqueNativeConfiguration() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        byte[] config = "{\"bundle id\":\"com.apple.NTKPhotoFaceBundle\",\"customization\":{\"color\":\"native-token\"},\"complications\":{\"bottom\":{\"descriptor\":{\"intent\":\"opaque\"}}}}".getBytes(StandardCharsets.UTF_8);
        byte[] resource = {0, 1, 2, 3, 4, 5};
        byte[] zip = faceArchive(config, "Resources/photo.jpg", resource);
        base.configurations.put(FACE, config);
        base.archives.put(FACE, zip);
        try (var plan = ClockFaceDeltaPlan.duplicate(base, FACE, NEW_FACE)) {
            var changes = plan.copyChanges();
            try (var message = ClockFaceSyncFrame.decodeChange(changes.get(0))) {
                assertArrayEquals(zip, message.payload());
            }
            var observed = ClockFaceDeltaTest.apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            assertArrayEquals(zip, observed.archives.get(NEW_FACE));
            try (var input = new ZipInputStream(new ByteArrayInputStream(zip))) {
                input.getNextEntry();
                input.closeEntry();
                input.getNextEntry();
                assertArrayEquals(resource, input.readAllBytes());
            }
        }
        var restored = ClockFaceCollection.decode(base.encode());
        assertArrayEquals(zip, restored.archives.get(FACE));
        var projected = ClockFaceObservationCodec.fromCollection(UUID.randomUUID(), UUID.randomUUID(), restored);
        var decoded = ClockFaceObservationCodec.decode(ClockFaceObservationCodec.encode(projected));
        assertArrayEquals(zip, Base64.getDecoder().decode(decoded.faces().get(0).archiveBase64()));
    }

    @Test
    public void legacySnapshotsCannotInventPackagesAndConfigurationEditsPreserveResources() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        var saved = base.encode();
        saved.remove("archives");
        var legacy = ClockFaceCollection.decode(saved);
        assertTrue(legacy.archives.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.duplicate(legacy, FACE, NEW_FACE));
        byte[] resource = {0, 12, 32, 64};
        base.archives.put(FACE, faceArchive(base.configurations.get(FACE), "Resources/photo.jpg", resource));
        byte[] changed = "{\"bundle id\":\"com.apple.NTKLeghornFaceBundle\",\"customization\":{\"color\":\"changed\"}}".getBytes(StandardCharsets.UTF_8);
        byte[] change = NtkFaceChangeEncoder.update(FACE, changed);
        try (var message = ClockFaceSyncFrame.decodeChange(change)) {
            base.apply(message);
        }
        assertArrayEquals(changed, NtkFacePayloadCodec.configurationFromZip(base.nativePackage(FACE)));
        assertTrue(base.complete());
        try (var input = new ZipInputStream(new ByteArrayInputStream(base.nativePackage(FACE)))) {
            input.getNextEntry();
            input.closeEntry();
            input.getNextEntry();
            assertArrayEquals(resource, input.readAllBytes());
        }
        try (var message = ClockFaceSyncFrame.decodeChange(change)) {
            legacy.apply(message);
        }
        assertNull(legacy.nativePackage(FACE));
    }

    @Test
    public void newFamilyNeedsActualReadbackAndTraversalOversizedArchivesAndCollectionCollisionsAreRefused() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        byte[] unknown = "{\"bundle id\":\"com.apple.Unknown\"}".getBytes(StandardCharsets.UTF_8);
        byte[] unsupported = faceArchive(unknown, null, null);
        try (var plan = ClockFaceDeltaPlan.add(base, NEW_FACE, unsupported)) {
            assertFalse(plan.matches(base));
            assertEquals(1, base.configurations.size());
        }
        byte[] unsafe = faceArchive(base.configurations.get(FACE), "../escape", new byte[1]);
        assertThrows(IOException.class, () -> ClockFaceDeltaPlan.add(base, NEW_FACE, unsafe));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.add(base, FACE, base.archives.get(FACE)));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.add(base, NEW_FACE, new byte[NativeFacePackageStore.MAX_PACKAGE_BYTES + 1]));
    }
}
