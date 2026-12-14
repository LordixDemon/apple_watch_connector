package dev.applewatchandroid.bridge;

import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.FACE;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.NEW_FACE;
import static dev.applewatchandroid.bridge.ClockFaceDeltaTest.NOW;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public final class NtkFaceAndDescriptorTest {

    private static final String FAILED = "1791257602340-clockface-sync-5138770744153146533.bin";
    private static final long ENVELOPE_NOW = 1_800_000_000_000L;
    private static final double STAMP = ENVELOPE_NOW / 1000.0 - WatchSettingsCodec.APPLE_EPOCH_UNIX_SECONDS;
    private static final UUID ENVELOPE_PAIR = UUID.randomUUID();
    private static final UUID ENVELOPE_EPOCH = UUID.randomUUID();

    // --- NtkComplicationDescriptorTest ---

    @Test
    public void decodesAllNinetyNineActualWatchDescriptorsAndRetainsOpaqueIntents() throws Exception {
        int total = 0;
        int intents = 0;
        for (Path file : BridgeTestResources.listDirectory("clockface-355-descriptors")) {
            try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(Files.readAllBytes(file));
                 NtkSyncMessageCodec.Message message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
                var descriptor = message.complicationDescriptor();
                assertNotNull(descriptor);
                assertEquals(6, message.type());
                assertNotNull(descriptor.identifier());
                assertFalse(descriptor.supportedFamilies().isEmpty());
                assertTrue(descriptor.userInfo().get("registrationDate") instanceof Double);
                assertTrue(descriptor.userInfo().get("protectionLevel") instanceof Long);
                var widget = descriptor.widgetDescriptor();
                assertNotNull(widget);
                assertNotNull(widget.extensionBundleIdentifier());
                if (widget.intentReference() != null) {
                    intents++;
                    byte[] bytes = widget.intentReference().intentData();
                    assertNotNull(bytes);
                    byte first = bytes[0];
                    bytes[0] ^= 1;
                    assertEquals(first, widget.intentReference().intentData()[0]);
                }
                total++;
            }
        }
        assertEquals(99, total);
        assertEquals(27, intents);
    }

    @Test
    public void previouslyRejectedBatchSixtySevenDecodesWithNativeFieldsAndDefensiveOwnership() throws Exception {
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(failed());
             NtkSyncMessageCodec.Message message = ClockFaceSyncFrame.decodeChange(frame.changes.get(0))) {
            assertEquals(67, frame.batchIndex);
            var descriptor = message.complicationDescriptor();
            assertEquals("Недавние переводы", descriptor.displayName());
            assertEquals("ru_UA", descriptor.locale());
            assertEquals(List.of(11L), descriptor.supportedFamilies());
            assertEquals("com.apple.NanoTranslate", descriptor.widgetDescriptor().containerBundleIdentifier());
            assertEquals("NanoTranslateWidget", descriptor.widgetDescriptor().kind());
            assertEquals(6490701424575041387L, descriptor.widgetDescriptor().intentReference().indexingHash());
            assertFalse(descriptor.needsAppNotify());
            assertThrows(UnsupportedOperationException.class, () -> descriptor.supportedFamilies().add(1L));
            var copy = new NtkSyncMessageCodec.Message(message.type(), null, message.payload(), null,
                    message.progress(), null, null, null, null, 0, 0, 0, descriptor);
            assertTrue(copy.complicationDescriptor().same(descriptor));
            byte[] original = descriptor.widgetDescriptor().intentReference().intentData();
            copy.close();
            assertArrayEquals(original, descriptor.widgetDescriptor().intentReference().intentData());
        }
    }

    @Test
    public void refusesExecutableClassesCyclesAndUnknownDescriptorFields() throws Exception {
        Map<String, Object> root = archive();
        Map<String, Object> descriptor = descriptor(root);
        Map<String, Object> clazz = map(resolve(root, descriptor.get("$class")));
        clazz.put("$classname", "UnexpectedExecutableClass");
        refuses(root);
        root = archive();
        descriptor(root).put("widgetDescriptor", message(root).get("complicationDescriptor"));
        refuses(root);
        root = archive();
        descriptor(root).put("newUnknownField", false);
        refuses(root);
        root = archive();
        descriptor(root).put("needsAppNotify", 1L);
        refuses(root);
    }

    @Test
    public void refusesDuplicateInvalidFamiliesAndDictionaryKeys() throws Exception {
        Map<String, Object> root = archive();
        Map<String, Object> families = map(resolve(root, descriptor(root).get("supportedFamilies")));
        @SuppressWarnings("unchecked") List<Object> values = (List<Object>) families.get("NS.objects");
        values.add(values.get(0));
        refuses(root);
        root = archive();
        families = map(resolve(root, descriptor(root).get("supportedFamilies")));
        @SuppressWarnings("unchecked") List<Object> badValues = (List<Object>) families.get("NS.objects");
        objects(root).set(((AppleBinaryPropertyList.Uid) badValues.get(0)).value(), -1L);
        refuses(root);
        root = archive();
        var info = map(resolve(root, descriptor(root).get("userInfo")));
        @SuppressWarnings("unchecked") List<Object> keys = (List<Object>) info.get("NS.keys");
        keys.set(1, keys.get(0));
        refuses(root);
        root = archive();
        info = map(resolve(root, descriptor(root).get("userInfo")));
        @SuppressWarnings("unchecked") List<Object> badInfo = (List<Object>) info.get("NS.objects");
        badInfo.set(0, descriptor(root).get("userInfo"));
        refuses(root);
    }

    @Test
    public void refusesNonfiniteMetadataForgedIntentAndWrongUserActivityType() throws Exception {
        Map<String, Object> root = archive();
        var info = map(resolve(root, descriptor(root).get("userInfo")));
        @SuppressWarnings("unchecked") List<Object> values = (List<Object>) info.get("NS.objects");
        objects(root).set(((AppleBinaryPropertyList.Uid) values.get(0)).value(), 1.125);
        byte[] nonfinite = AppleBinaryPropertyList.encode(root);
        byte[] marker = ByteBuffer.allocate(8).putDouble(1.125).array();
        boolean replaced = false;
        for (int offset = 1; offset + 8 <= nonfinite.length; offset++) {
            if (nonfinite[offset - 1] == 0x23 && Arrays.equals(marker,
                    Arrays.copyOfRange(nonfinite, offset, offset + 8))) {
                ByteBuffer.wrap(nonfinite, offset, 8).putDouble(Double.NaN);
                replaced = true;
                break;
            }
        }
        assertTrue(replaced);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(nonfinite));
        root = archive();
        var widget = map(resolve(root, descriptor(root).get("widgetDescriptor")));
        var intent = map(resolve(root, widget.get("intentReference")));
        intent.put("indexingHash", "6490701424575041387");
        refuses(root);
        root = archive();
        widget = map(resolve(root, descriptor(root).get("widgetDescriptor")));
        intent = map(resolve(root, widget.get("intentReference")));
        intent.put("intentData", descriptor(root).get("widgetDescriptor"));
        refuses(root);
        root = archive();
        descriptor(root).put("userActivity", message(root).get("payload"));
        refuses(root);
    }

    @Test
    public void nativeActivityAndNestedUserInfoRemainOpaqueImmutableAndParticipateInIdentity() throws Exception {
        byte[] bytes = BridgeTestResources.readBytes("clockface-399-activity-descriptor.bplist");
        var values = NtkSyncMessageCodec.descriptors(bytes);
        try {
            var descriptor = values.get(0);
            assertTrue(descriptor.needsAppNotify());
            assertEquals(1068, descriptor.encodedUserActivity().length());
            assertTrue(descriptor.encodedUserActivity().startsWith("YnBsaXN0"));
            @SuppressWarnings("unchecked") var nested = (Map<String, Object>) descriptor.userInfo().get("nested");
            @SuppressWarnings("unchecked") var items = (List<Object>) nested.get("values");
            assertEquals(List.of("one", 7L, true), items);
            assertThrows(UnsupportedOperationException.class, () -> nested.put("changed", true));
            assertThrows(UnsupportedOperationException.class, () -> items.add("changed"));
            var copy = descriptor.copy();
            assertTrue(descriptor.same(copy));
            var changed = new NtkSyncMessageCodec.ComplicationDescriptor(descriptor.identifier(),
                    descriptor.displayName(), descriptor.locale(), descriptor.supportedFamilies(),
                    descriptor.userInfo(), descriptor.needsAppNotify(), null, "different-opaque-data");
            assertFalse(descriptor.same(changed));
        } finally {
            values.forEach(NtkSyncMessageCodec.ComplicationDescriptor::clearIntent);
        }
    }

    @Test
    public void activityTextHasItsOwnBoundAndNeverAcceptsAnObjectArchiveInPlaceOfText() throws Exception {
        Map<String, Object> root = archive();
        objects(root).add("a".repeat(NtkFacePayloadCodec.MAX_CONFIG_BYTES + 1));
        descriptor(root).put("userActivity", new AppleBinaryPropertyList.Uid(objects(root).size() - 1));
        refuses(root);
        root = archive();
        // The opaque text is retained as-is, not decoded into application objects.
        objects(root).add("not-an-executable-object");
        descriptor(root).put("userActivity", new AppleBinaryPropertyList.Uid(objects(root).size() - 1));
        try (var message = NtkSyncMessageCodec.decode(AppleBinaryPropertyList.encode(root))) {
            assertEquals("not-an-executable-object", message.complicationDescriptor().encodedUserActivity());
        }
    }

    @Test
    public void nestedMetadataRejectsCyclesUnknownClassesAndExcessiveDepth() throws Exception {
        Map<String, Object> root = archive();
        var info = map(resolve(root, descriptor(root).get("userInfo")));
        @SuppressWarnings("unchecked") var values = (List<Object>) info.get("NS.objects");
        values.set(0, descriptor(root).get("userInfo"));
        refuses(root);
        root = archive();
        info = map(resolve(root, descriptor(root).get("userInfo")));
        map(resolve(root, info.get("$class"))).put("$classname", "NSInvocation");
        refuses(root);
        root = archive();
        info = map(resolve(root, descriptor(root).get("userInfo")));
        Object chain = descriptor(root).get("userInfo");
        // Reuse the genuine NSDictionary class/keys, wrapping the prior object.
        for (int i = 0; i < 17; i++) {
            var wrapped = new LinkedHashMap<>(info);
            @SuppressWarnings("unchecked") var keys = (List<Object>) info.get("NS.keys");
            wrapped.put("NS.keys", List.of(keys.get(0)));
            wrapped.put("NS.objects", List.of(chain));
            objects(root).add(wrapped);
            chain = new AppleBinaryPropertyList.Uid(objects(root).size() - 1);
        }
        descriptor(root).put("userInfo", chain);
        refuses(root);
    }

    @Test
    public void nestedMetadataTraversalWorkIsBoundedEvenWithSharedScalarReferences() throws Exception {
        Map<String, Object> root = archive();
        var info = map(resolve(root, descriptor(root).get("userInfo")));
        @SuppressWarnings("unchecked") var values = (List<Object>) info.get("NS.objects");
        var array = new LinkedHashMap<>(map(resolve(root, descriptor(root).get("supportedFamilies"))));
        array.put("NS.objects", Collections.nCopies(2048, values.get(1)));
        objects(root).add(array);
        values.set(0, new AppleBinaryPropertyList.Uid(objects(root).size() - 1));
        refuses(root);
    }

    private byte[] failed() throws IOException {
        return BridgeTestResources.readBytes("clockface-355-descriptors/" + FAILED);
    }

    private Map<String, Object> archive() throws Exception {
        try (ClockFaceSyncFrame frame = ClockFaceSyncFrame.parse(failed())) {
            byte[] change = frame.changes.get(0);
            for (int offset = 0; offset + 8 <= change.length; offset++) {
                if (new String(change, offset, 8, StandardCharsets.US_ASCII).equals("bplist00")) {
                    return map(mutable(AppleBinaryPropertyList.decode(Arrays.copyOfRange(change, offset, change.length))));
                }
            }
            throw new AssertionError("Missing actual archive");
        }
    }

    private static void refuses(Map<String, Object> root) {
        byte[] encoded = AppleBinaryPropertyList.encode(root);
        assertThrows(IllegalArgumentException.class, () -> NtkSyncMessageCodec.decode(encoded));
    }

    private static Object mutable(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet()) {
                result.put(entry.getKey(), mutable(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object item : list) {
                result.add(mutable(item));
            }
            return result;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> objects(Map<String, Object> root) {
        return (List<Object>) root.get("$objects");
    }

    private static Object resolve(Map<String, Object> root, Object uid) {
        return objects(root).get(((AppleBinaryPropertyList.Uid) uid).value());
    }

    private static Map<String, Object> message(Map<String, Object> root) {
        return map(resolve(root, map(root.get("$top")).get("root")));
    }

    private static Map<String, Object> descriptor(Map<String, Object> root) {
        return map(resolve(root, message(root).get("complicationDescriptor")));
    }

    // --- NtkFaceResourcesTest ---

    @Test
    public void originalGreenfieldPackageMatchesNativeReadbackWithoutSharingPresentation() throws Exception {
        byte[] shared = BridgeTestResources.readBytes("clockface-402-greenfield.watchface");
        byte[] nativeWire = BridgeTestResources.readBytes("clockface-402-greenfield-wire.watchface");
        assertEquals(Set.of("face.json", "metadata.json", "snapshot.png", "no_borders_snapshot.png"), unzip(shared).keySet());
        assertEquals(Set.of("face.json"), unzip(nativeWire).keySet());
        assertEquals(BoundedJson.decode(NtkFacePayloadCodec.configurationFromZip(shared), 131072),
                BoundedJson.decode(NtkFacePayloadCodec.configurationFromZip(nativeWire), 131072));
        assertTrue(NtkFacePayloadCodec.resourceDigests(shared).isEmpty());
        byte[] wire = NtkFacePayloadCodec.wireArchive(shared);
        assertArrayEquals(shared, BridgeTestResources.readBytes("clockface-402-greenfield.watchface"));
        assertEquals(Set.of("face.json"), unzip(wire).keySet());
        assertTrue(wire.length < 1024);
        assertArrayEquals(unzip(shared).get("face.json"), unzip(wire).get("face.json"));
        var base = ClockFaceDeltaTest.baseline();
        try (var plan = ClockFaceDeltaPlan.add(base, NEW_FACE, shared)) {
            var observed = ClockFaceDeltaTest.apply(plan, base, NOW + 1);
            observed.archives.put(NEW_FACE, nativeWire);
            assertTrue(plan.matches(observed));
            String changed = new String(observed.configurations.get(NEW_FACE), StandardCharsets.UTF_8)
                    .replace("analog", "digital");
            observed.configurations.put(NEW_FACE, changed.getBytes(StandardCharsets.UTF_8));
            assertFalse(plan.matches(observed));
        }
    }

    @Test
    public void sharingExceptionsNeverExcludeNestedOrUnknownResources() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        var files = new LinkedHashMap<>(unzip(BridgeTestResources.readBytes("clockface-402-greenfield.watchface")));
        files.put("Resources/metadata.json", new byte[]{1});
        files.put("Resources/snapshot.png", new byte[]{2});
        files.put("Resources/no_borders_snapshot.png", new byte[]{3});
        files.put("opaque.bin", new byte[]{4});
        byte[] shared = zip(files);
        byte[] wire = NtkFacePayloadCodec.wireArchive(shared);
        assertEquals(Set.of("face.json", "Resources/metadata.json", "Resources/snapshot.png", "Resources/no_borders_snapshot.png", "opaque.bin"), unzip(wire).keySet());
        for (String name : unzip(wire).keySet()) {
            assertArrayEquals(files.get(name), unzip(wire).get(name));
        }
        assertEquals(Set.of("Resources/metadata.json", "Resources/snapshot.png", "Resources/no_borders_snapshot.png", "opaque.bin"),
                NtkFacePayloadCodec.resourceDigests(shared).keySet());
        try (var plan = ClockFaceDeltaPlan.add(base, NEW_FACE, shared)) {
            var observed = ClockFaceDeltaTest.apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            for (String resource : NtkFacePayloadCodec.resourceDigests(shared).keySet()) {
                var missing = new LinkedHashMap<>(files);
                missing.remove(resource);
                observed.archives.put(NEW_FACE, zip(missing));
                assertFalse(plan.matches(observed));
                var altered = new LinkedHashMap<>(files);
                altered.put(resource, new byte[]{99});
                observed.archives.put(NEW_FACE, zip(altered));
                assertFalse(plan.matches(observed));
            }
        }
    }

    private static byte[] zip(Map<String, byte[]> files) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                files.put(entry.getName(), zip.readAllBytes());
            }
        }
        return files;
    }

    @Test
    public void nativeTypeTwoUsesRootResourcesAndReplacesRatherThanOverlays() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        byte[] config = base.configurations.get(FACE);
        byte[] original = zip(Map.of("face.json", config, "metadata.json", new byte[]{9},
                "Resources/Images.plist", new byte[]{1}, "Resources/old.jpg", new byte[]{2},
                "Resources/depth/old.bin", new byte[]{3}));
        byte[] replacement = zip(Map.of("face.json", config, "Resources/Images.plist", new byte[]{4},
                "Resources/new.jpg", new byte[]{5}));
        base.archives.put(FACE, original);
        try (var plan = ClockFaceDeltaPlan.resources(base, FACE, replacement, NativeFacePackageStore.hash(original))) {
            var changes = plan.copyChanges();
            assertEquals(1, changes.size());
            try (var message = ClockFaceSyncFrame.decodeChange(changes.get(0))) {
                assertEquals(2, message.type());
                assertEquals(FACE, message.faceUuid().toString());
                assertEquals(Set.of("Images.plist", "new.jpg"), unzip(message.payload()).keySet());
            }
            var observed = ClockFaceDeltaTest.apply(plan, base, NOW + 1);
            assertTrue(plan.matches(observed));
            assertEquals(base.ordered, observed.ordered);
            assertEquals(base.selected, observed.selected);
            assertArrayEquals(config, observed.configurations.get(FACE));
            var files = unzip(observed.nativePackage(FACE));
            assertEquals(Set.of("face.json", "metadata.json", "Resources/Images.plist", "Resources/new.jpg"), files.keySet());
            assertArrayEquals(new byte[]{9}, files.get("metadata.json"));
            files.put("Resources/old.jpg", new byte[]{2});
            observed.archives.put(FACE, zip(files));
            assertFalse(plan.matches(observed)); // deletion is part of the resource proof
            files.remove("Resources/old.jpg");
            files.put("Resources/new.jpg", new byte[]{6});
            observed.archives.put(FACE, zip(files));
            assertFalse(plan.matches(observed));
        }
    }

    @Test
    public void stalePackageAndChangedConfigurationAreRejectedBeforeEncoding() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        byte[] config = base.configurations.get(FACE);
        byte[] archive = zip(Map.of("face.json", config, "Resources/Images.plist", new byte[]{1}));
        String hash = NativeFacePackageStore.hash(base.nativePackage(FACE));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.resources(base, FACE, archive, "0".repeat(64)));
        byte[] other = zip(Map.of("face.json", "{\"bundle id\":\"different\"}".getBytes(StandardCharsets.UTF_8), "Resources/Images.plist", new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.resources(base, FACE, other, hash));
        assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaPlan.resources(base, NEW_FACE, archive, hash));
    }

    @Test
    public void largeResourcesRetainTypeUuidAndWideLoadMetadataAcrossEveryPart() throws Exception {
        byte[] image = new byte[300000];
        new Random(9).nextBytes(image);
        byte[] resources = zip(Map.of("Images.plist", new byte[]{1}, "large.jpg", image));
        var parts = NtkFaceChangeEncoder.resourceParts(FACE, resources);
        assertEquals(3, parts.size());
        var assembled = new ByteArrayOutputStream();
        UUID load = null;
        for (int i = 0; i < parts.size(); i++) {
            try (var message = ClockFaceSyncFrame.decodeChange(parts.get(i))) {
                assertEquals(2, message.type());
                assertEquals(FACE, message.faceUuid().toString());
                assertTrue(message.multipart());
                if (load == null) {
                    load = message.wideLoadId();
                } else {
                    assertEquals(load, message.wideLoadId());
                }
                assertEquals(3, message.numberOfParts());
                assertEquals(i, message.partNumber());
                assembled.write(message.payload());
            }
        }
        assertArrayEquals(resources, assembled.toByteArray());
    }

    @Test
    public void wrongWrapperTraversalAmbiguousPathsAndBombsAreRejected() throws Exception {
        for (String path : List.of("../bad", "/bad", "a/./b", "a//b", "a\\b", "face.json", "Resources/photo.jpg")) {
            byte[] bytes = zip(Map.of(path, new byte[]{1}));
            assertThrows(IOException.class, () -> NtkFaceResources.validate(bytes));
        }
        byte[] conflict = zip(Map.of("photo", new byte[]{1}, "photo/child", new byte[]{2}));
        assertThrows(IOException.class, () -> NtkFaceResources.validate(conflict));
        byte[] bomb = zip(Map.of("huge", new byte[32 * 1024 * 1024 + 1]));
        assertThrows(IOException.class, () -> NtkFaceResources.validate(bomb));
    }

    @Test
    public void stagedResourceCommandConsumesSealedFileButPinsOriginalPackage() throws Exception {
        var base = ClockFaceDeltaTest.baseline();
        byte[] config = base.configurations.get(FACE);
        byte[] archive = zip(Map.of("face.json", config, "Resources/Images.plist", new byte[]{1}));
        var directory = Files.createTempDirectory("native-resource-staged");
        var token = UUID.randomUUID().toString();
        var file = directory.resolve(token + ".watchface");
        try {
            Files.write(file, archive);
            var command = ClockFaceDeltaCommand.parse(ClockFaceDeltaCommand.RESOURCES_FILE + FACE + ":" + token + ":"
                    + NativeFacePackageStore.hash(archive) + ":" + NativeFacePackageStore.hash(base.nativePackage(FACE)));
            assertEquals(ClockFaceDeltaPlan.Kind.RESOURCES, command.kind());
            try (var plan = command.plan(base, directory)) {
                assertEquals(ClockFaceDeltaPlan.Kind.RESOURCES, plan.kind);
            }
            assertFalse(Files.exists(file));
            assertThrows(IllegalArgumentException.class, () -> ClockFaceDeltaCommand.parse(ClockFaceDeltaCommand.RESOURCES_FILE
                    + FACE + ":" + token + ":" + NativeFacePackageStore.hash(archive)));
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
        }
    }

    // --- NtkPreferenceEnvelopeTest ---

    private static byte[] mixed(String text, byte[] colors) {
        var selected = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.KEY, colors, true, STAMP);
        var automatic = new PairedSyncCodec.UserDefaultsKey(PigmentPreferenceCodec.AUTO_KEY,
                BinaryPropertyListCodec.encodeStringArray(List.of("futureColor")), true, STAMP);
        var monogram = new PairedSyncCodec.UserDefaultsKey(MonogramPreferenceCodec.KEY,
                BinaryPropertyListCodec.encodeStringRoot(text), true, STAMP);
        var message = new PairedSyncCodec.UserDefaultsMessage(STAMP, MonogramPreferenceCodec.DOMAIN,
                List.of(selected, automatic, monogram), false);
        try {
            return PairedSyncCodec.encode(message);
        } finally {
            message.destroy();
            selected.destroy();
            automatic.destroy();
            monogram.destroy();
        }
    }

    @Test
    public void sameOwnedReceiptIsVisibleBeforeEitherListenerRuns() {
        var dispatcher = BridgeIpcDispatcher.getInstance();
        var count = new AtomicInteger();
        Runnable verify = () -> {
            assertEquals(List.of("futureColor"), dispatcher.pigmentPreferences(ENVELOPE_PAIR, ENVELOPE_EPOCH).names());
            assertEquals("É", dispatcher.monogramPreferences(ENVELOPE_PAIR, ENVELOPE_EPOCH).text());
            assertEquals(ENVELOPE_NOW, dispatcher.monogramPreferences(ENVELOPE_PAIR, ENVELOPE_EPOCH).observedAt());
            count.incrementAndGet();
        };
        BridgeIpcDispatcher.OnPigmentPreferencesListener colors = verify::run;
        BridgeIpcDispatcher.OnMonogramPreferencesListener text = verify::run;
        dispatcher.updateConnectionState(false, "test");
        dispatcher.updateConnectionState(true, "test");
        dispatcher.addPigmentPreferencesListener(colors);
        dispatcher.addMonogramPreferencesListener(text);
        try (var event = new BridgeApplicationEventCodec.Event(PairedSyncCodec.PREFERRED_SERVICE, 0, false,
                mixed("É", BinaryPropertyListCodec.encodeStringArray(List.of("futureColor"))))) {
            dispatcher.observeNativePreferences(event, ENVELOPE_PAIR, ENVELOPE_EPOCH, ENVELOPE_NOW);
            assertEquals(2, count.get());
            dispatcher.observeNativePreferences(event, ENVELOPE_PAIR, ENVELOPE_EPOCH, ENVELOPE_NOW);
            assertEquals(2, count.get());
            dispatcher.removePigmentPreferencesListener(colors);
            dispatcher.removeMonogramPreferencesListener(text);
            dispatcher.observeNativePreferences(event, UUID.randomUUID(), UUID.randomUUID(), ENVELOPE_NOW);
            assertNull(dispatcher.pigmentPreferences(ENVELOPE_PAIR, ENVELOPE_EPOCH));
            assertNull(dispatcher.monogramPreferences(ENVELOPE_PAIR, ENVELOPE_EPOCH));
        } finally {
            dispatcher.removePigmentPreferencesListener(colors);
            dispatcher.removeMonogramPreferencesListener(text);
            dispatcher.updateConnectionState(false, "test");
        }
    }

    @Test
    public void malformedKnownValueDoesNotHideUnrelatedValidPreference() {
        try (var envelope = NtkPreferenceEnvelope.decode(mixed("😀",
                BinaryPropertyListCodec.encodeStringArray(List.of("blue"))), ENVELOPE_NOW)) {
            assertTrue(MonogramPreferenceCodec.decodeObserved(envelope).isEmpty());
            assertEquals(List.of("blue"), PigmentPreferenceCodec.decodeObservedLists(envelope)
                    .get(PigmentPreferenceCodec.KEY).get(0).names());
        }
        try (var envelope = NtkPreferenceEnvelope.decode(mixed("AB",
                BinaryPropertyListCodec.encodeBoolean(true)), ENVELOPE_NOW)) {
            assertTrue(PigmentPreferenceCodec.decodeObservedLists(envelope).get(PigmentPreferenceCodec.KEY).isEmpty());
            assertEquals("AB", MonogramPreferenceCodec.decodeObserved(envelope).get(0).text());
            assertEquals(List.of("futureColor"), PigmentPreferenceCodec.decodeObservedLists(envelope)
                    .get(PigmentPreferenceCodec.AUTO_KEY).get(0).names());
        }
    }

    @Test
    public void rejectedEnvelopeCannotEstablishAnyProjection() {
        byte[] data = mixed("AB", BinaryPropertyListCodec.encodeStringArray(List.of("blue")));
        for (long clock : new long[]{0, -1, ENVELOPE_NOW - 6000}) {
            assertThrows(IllegalArgumentException.class, () -> NtkPreferenceEnvelope.decode(data, clock));
        }
        assertThrows(IllegalArgumentException.class,
                () -> NtkPreferenceEnvelope.decode(Arrays.copyOf(data, 5), ENVELOPE_NOW));
    }

    @Test
    public void nativePerGizmoTwoWayStringWireMatchesIndependentFixture() {
        byte[] expected = Base64.getDecoder().decode(
                "CQAAIKe0NchBEhVjb20uYXBwbGUuTmFub1RpbWVLaXQaSQoOY3VzdG9tTW9ub2dyYW0SLGJwbGlzdDAwYQDJCAAAAAAAAAEBAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAALGAEhAAAgp7Q1yEE=");
        assertArrayEquals(expected, MonogramPreferenceCodec.encodeChangeAt("É", 812345678.25));
        var message = PairedSyncCodec.decodeInbound(expected);
        var keys = message.keys();
        try {
            assertEquals(1, keys.size());
            assertEquals("customMonogram", keys.get(0).key);
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertEquals(message.timestamp, keys.get(0).timestamp, 0);
            assertEquals("É", BinaryPropertyListCodec.decodeStringRoot(keys.get(0).value()));
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
        for (String invalid : Arrays.asList(null, "", "ABCDEF", "😀", "\ud800")) {
            assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCodec.encodeChangeAt(invalid, STAMP));
        }
        for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> MonogramPreferenceCodec.encodeChangeAt("AB", invalid));
        }
    }
}
