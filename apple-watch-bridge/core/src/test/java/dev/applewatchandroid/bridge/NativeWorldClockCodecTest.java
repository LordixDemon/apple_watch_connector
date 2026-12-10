package dev.applewatchandroid.bridge;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public final class NativeWorldClockCodecTest {
    private final NativeWorldClockCodec.City city =
            new NativeWorldClockCodec.City("Test City", "UTC", "ZZ", "Test Region");

    @Test
    public void cityInputContainsNativeResolverFields() {
        var expected = List.of(0.0, 0.0, 0L, "UTC", "en_US", "Test City", "Test Region",
                "Test City", "Test Region", "Test City:Test Region");
        assertEquals(List.of(expected), AppleBinaryPropertyList.decode(
                NativeWorldClockCodec.encodeCities(List.of(city))));
    }

    @Test
    public void oldCustomRecordCannotBeReimported() {
        byte[] list = AppleBinaryPropertyList.encode(List.of(Map.of("name", "Test City")));
        String command =
                NativeWorldClockCodec.COMMAND + java.util.Base64.getEncoder().encodeToString(list);
        assertFalse(OperationalCommandPolicy.isAllowed(command));
    }

    @Test
    public void commandOnlyWritesNativeCityListAndModificationDate() {
        long now = 1793750400125L;
        var command = NativeWorldClockCodec.command(List.of(city));
        assertTrue(OperationalCommandPolicy.isAllowed(command));
        var message =
                PairedSyncCodec.decodeInbound(NativeWorldClockCodec.commandPayload(command, now));
        var keys = message.keys();
        try {
            assertEquals("com.apple.mobiletimer", message.domain);
            assertEquals(
                    List.of("cities", "citiesLastModified", "DefaultCityAdded"),
                    keys.stream().map(x -> x.key).toList());
            assertEquals(1, ((List<?>) AppleBinaryPropertyList.decode(keys.get(0).value())).size());
            assertEquals(
                    new AppleBinaryPropertyList.CocoaDate(now / 1000.0 - 978307200),
                    AppleBinaryPropertyList.decode(keys.get(1).value()));
            assertEquals(Boolean.TRUE, keys.get(0).twoWaySync);
            assertEquals(Boolean.TRUE, AppleBinaryPropertyList.decode(keys.get(2).value()));
        } finally {
            message.destroy();
            keys.forEach(PairedSyncCodec.UserDefaultsKey::destroy);
        }
    }

    @Test
    public void malformedListsCannotSmugglePreferenceWrites() {
        assertThrows(
                IllegalArgumentException.class, () -> NativeWorldClockCodec.command(List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        NativeWorldClockCodec.command(
                                List.of(
                                        new NativeWorldClockCodec.City(
                                                "City", "Not/A_Timezone", "ZZ", "Test Region"))));
        String smuggled =
                NativeWorldClockCodec.COMMAND
                        + java.util.Base64.getEncoder()
                                .encodeToString(
                                        AppleBinaryPropertyList.encode(
                                                Map.of(
                                                        "domain",
                                                        "com.apple.nanoprefsyncd",
                                                        "past-initial-sync",
                                                        true)));
        assertFalse(OperationalCommandPolicy.isAllowed(smuggled));
        assertFalse(
                OperationalCommandPolicy.isAllowed(
                        NativeWorldClockCodec.command(List.of(city)) + "\nERASE"));
    }

    @Test
    public void unscopedPreferenceCacheCannotReplayCitiesToAnotherPair() throws Exception {
        var directory = java.nio.file.Files.createTempDirectory("world-clock-pair");
        var file = directory.resolve("prefs.v1");
        PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
        var message =
                PairedSyncCodec.decodeInbound(
                        NativeWorldClockCodec.commandPayload(
                                NativeWorldClockCodec.command(List.of(city)), 1793750400125L));
        try {
            PairedSyncPreferenceStore.merge(message);
            PairedSyncPreferenceStore.setStoreFileForTesting(file.toFile());
            assertTrue(PairedSyncPreferenceStore.twoWayPayloads().isEmpty());
        } finally {
            message.destroy();
            PairedSyncPreferenceStore.setStoreFileForTesting(null);
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(directory);
        }
    }
}
