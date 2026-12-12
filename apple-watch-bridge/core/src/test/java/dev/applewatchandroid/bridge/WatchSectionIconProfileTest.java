package dev.applewatchandroid.bridge;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public final class WatchSectionIconProfileTest {

    @Test
    public void maps49mmUltraAndDefaultFallback() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(30, 258),
                new WatchSectionIconProfile.VariantSpec(28, 66));

        for (String model : List.of("Watch6,18", "Watch7,5", "Watch7,12")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.ULTRA_49MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }

        // Null, blank, and unknown values fall back to Ultra 49mm (NRDeviceSize=7).
        for (String fallback : new String[]{null, "", "   ", "Watch99,1", "iPhone18,1"}) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(fallback);
            assertEquals(WatchSectionIconProfile.ULTRA_49MM, profile);
            assertEquals(expected, profile.variants());
            assertFalse(profile.precomposed());
        }
    }

    @Test
    public void maps45And46mmModels() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(23, 234),
                new WatchSectionIconProfile.VariantSpec(21, 66));

        for (String model : List.of(
                "Watch6,7", "Watch6,9", "Watch6,15", "Watch6,17",
                "Watch7,2", "Watch7,4", "Watch7,9", "Watch7,11", "Watch7,18", "Watch7,20")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LARGE_45_46MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void maps44mmModels() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(16, 216),
                new WatchSectionIconProfile.VariantSpec(19, 58));

        for (String model : List.of(
                "Watch4,2", "Watch4,4",
                "Watch5,2", "Watch5,4", "Watch5,10", "Watch5,12",
                "Watch6,2", "Watch6,4", "Watch6,11", "Watch6,13",
                "Watch7,14", "Watch7,16")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.MEDIUM_44MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void maps40To42mmSeries4Through11Models() {
        List<WatchSectionIconProfile.VariantSpec> expected = List.of(
                new WatchSectionIconProfile.VariantSpec(9, 100),
                new WatchSectionIconProfile.VariantSpec(13, 58),
                new WatchSectionIconProfile.VariantSpec(19, 58));

        for (String model : List.of(
                "Watch4,1", "Watch4,3",
                "Watch5,1", "Watch5,3", "Watch5,9", "Watch5,11",
                "Watch6,1", "Watch6,3", "Watch6,6", "Watch6,8",
                "Watch6,10", "Watch6,12", "Watch6,14", "Watch6,16",
                "Watch7,1", "Watch7,3", "Watch7,8", "Watch7,10",
                "Watch7,13", "Watch7,15", "Watch7,17", "Watch7,19")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.COMPACT_40_41_42MM, profile);
            assertEquals(model, expected, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void mapsLegacy42mmAnd38mmSeries0Through3Models() {
        List<WatchSectionIconProfile.VariantSpec> expected42 = List.of(
                new WatchSectionIconProfile.VariantSpec(5, 196),
                new WatchSectionIconProfile.VariantSpec(9, 88),
                new WatchSectionIconProfile.VariantSpec(13, 55));
        for (String model : List.of("Watch1,2", "Watch2,4", "Watch2,7", "Watch3,2", "Watch3,4")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LEGACY_42MM, profile);
            assertEquals(model, expected42, profile.variants());
            assertFalse(model, profile.precomposed());
        }

        List<WatchSectionIconProfile.VariantSpec> expected38 = List.of(
                new WatchSectionIconProfile.VariantSpec(3, 172),
                new WatchSectionIconProfile.VariantSpec(11, 48));
        for (String model : List.of("Watch1,1", "Watch2,3", "Watch2,6", "Watch3,1", "Watch3,3")) {
            WatchSectionIconProfile profile = WatchSectionIconProfile.forProductType(model);
            assertEquals(model, WatchSectionIconProfile.LEGACY_38MM, profile);
            assertEquals(model, expected38, profile.variants());
            assertFalse(model, profile.precomposed());
        }
    }

    @Test
    public void lookupIsCaseAndWhitespaceInsensitiveAndProfileIdsAreUnique() {
        assertEquals(WatchSectionIconProfile.LARGE_45_46MM, WatchSectionIconProfile.forProductType("  watch7,9 \t"));
        assertEquals(WatchSectionIconProfile.LEGACY_38MM, WatchSectionIconProfile.forProductType("WATCH1,1"));
        assertEquals(WatchSectionIconProfile.MEDIUM_44MM, WatchSectionIconProfile.forProductType(" Watch5,10 "));

        List<WatchSectionIconProfile> all = List.of(
                WatchSectionIconProfile.ULTRA_49MM,
                WatchSectionIconProfile.LARGE_45_46MM,
                WatchSectionIconProfile.MEDIUM_44MM,
                WatchSectionIconProfile.COMPACT_40_41_42MM,
                WatchSectionIconProfile.LEGACY_42MM,
                WatchSectionIconProfile.LEGACY_38MM);
        Set<String> ids = new HashSet<>();
        for (WatchSectionIconProfile profile : all) {
            assertFalse(profile.precomposed());
            assertTrue("Duplicate profileId: " + profile.profileId(), ids.add(profile.profileId()));
            assertThrows(UnsupportedOperationException.class,
                    () -> profile.variants().add(new WatchSectionIconProfile.VariantSpec(1, 32)));
        }
        assertEquals(6, ids.size());
        assertEquals(new WatchSectionIconProfile.VariantSpec(28, 66),
                WatchSectionIconProfile.ULTRA_49MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(21, 66),
                WatchSectionIconProfile.LARGE_45_46MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(19, 58),
                WatchSectionIconProfile.MEDIUM_44MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(19, 58),
                WatchSectionIconProfile.COMPACT_40_41_42MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(13, 55),
                WatchSectionIconProfile.LEGACY_42MM.subordinateIconVariant());
        assertEquals(new WatchSectionIconProfile.VariantSpec(11, 48),
                WatchSectionIconProfile.LEGACY_38MM.subordinateIconVariant());
    }
}
