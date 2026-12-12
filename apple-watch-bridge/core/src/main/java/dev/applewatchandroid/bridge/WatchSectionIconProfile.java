package dev.applewatchandroid.bridge;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable mapping from paired Apple Watch {@code productType} ({@code Watch1,1}..{@code Watch7,20})
 * to exact watchOS {@code BLTPBSectionIconVariant} format identifiers and {@code @2x} pixel dimensions.
 *
 * <p>All variants use {@code precomposed = false} so watchOS {@code Carousel} applies the native
 * Apple squircle mask ({@code ISImageDescriptor(shape=1)}) to full-bleed artwork without upscaling.</p>
 */
public final class WatchSectionIconProfile {

    /**
     * One {@code BLTPBSectionIconVariant} target format and square {@code @2x} pixel size.
     */
    public record VariantSpec(int format, int pixelSize) {
        public VariantSpec {
            if (format < 0) {
                throw new IllegalArgumentException("Invalid section icon format");
            }
            if (pixelSize <= 0 || pixelSize > 1024) {
                throw new IllegalArgumentException("Invalid section icon pixelSize");
            }
        }
    }

    /** 49mm Ultra (Ultra 1/2/3) and default fallback matching iOS 26.2 NanoRegistry NRDeviceSize=7. */
    public static final WatchSectionIconProfile ULTRA_49MM = new WatchSectionIconProfile(
            "ultra_49mm",
            List.of(new VariantSpec(30, 258), new VariantSpec(28, 66)));

    /** 45mm / 46mm (Series 7/8/9 45mm, Series 10/11 46mm). */
    public static final WatchSectionIconProfile LARGE_45_46MM = new WatchSectionIconProfile(
            "large_45_46mm",
            List.of(new VariantSpec(23, 234), new VariantSpec(21, 66)));

    /** 44mm (Series 4/5/6, SE 1/2/3 44mm). */
    public static final WatchSectionIconProfile MEDIUM_44MM = new WatchSectionIconProfile(
            "medium_44mm",
            List.of(new VariantSpec(16, 216), new VariantSpec(19, 58)));

    /** 40mm / 41mm / 42mm modern (Series 4-11 smaller cases, SE 1/2/3 40mm). */
    public static final WatchSectionIconProfile COMPACT_40_41_42MM = new WatchSectionIconProfile(
            "compact_40_41_42mm",
            List.of(new VariantSpec(9, 100), new VariantSpec(13, 58), new VariantSpec(19, 58)));

    /** 42mm legacy (Series 0-3). */
    public static final WatchSectionIconProfile LEGACY_42MM = new WatchSectionIconProfile(
            "legacy_42mm",
            List.of(new VariantSpec(5, 196), new VariantSpec(9, 88), new VariantSpec(13, 55)));

    /** 38mm legacy (Series 0-3). */
    public static final WatchSectionIconProfile LEGACY_38MM = new WatchSectionIconProfile(
            "legacy_38mm",
            List.of(new VariantSpec(3, 172), new VariantSpec(11, 48)));

    private static final Map<String, WatchSectionIconProfile> BY_PRODUCT_TYPE;

    static {
        Map<String, WatchSectionIconProfile> map = new HashMap<>();

        // 49mm Ultra
        register(map, ULTRA_49MM,
                "Watch6,18", "Watch7,5", "Watch7,12");

        // 45mm / 46mm
        register(map, LARGE_45_46MM,
                "Watch6,7", "Watch6,9",
                "Watch6,15", "Watch6,17",
                "Watch7,2", "Watch7,4",
                "Watch7,9", "Watch7,11",
                "Watch7,18", "Watch7,20");

        // 44mm
        register(map, MEDIUM_44MM,
                "Watch4,2", "Watch4,4",
                "Watch5,2", "Watch5,4", "Watch5,10", "Watch5,12",
                "Watch6,2", "Watch6,4", "Watch6,11", "Watch6,13",
                "Watch7,14", "Watch7,16");

        // 40mm / 41mm / 42mm (S4-S11 & SE 1-3)
        register(map, COMPACT_40_41_42MM,
                "Watch4,1", "Watch4,3",
                "Watch5,1", "Watch5,3", "Watch5,9", "Watch5,11",
                "Watch6,1", "Watch6,3", "Watch6,6", "Watch6,8",
                "Watch6,10", "Watch6,12", "Watch6,14", "Watch6,16",
                "Watch7,1", "Watch7,3", "Watch7,8", "Watch7,10",
                "Watch7,13", "Watch7,15", "Watch7,17", "Watch7,19");

        // 42mm legacy (S0-S3)
        register(map, LEGACY_42MM,
                "Watch1,2", "Watch2,4", "Watch2,7", "Watch3,2", "Watch3,4");

        // 38mm legacy (S0-S3)
        register(map, LEGACY_38MM,
                "Watch1,1", "Watch2,3", "Watch2,6", "Watch3,1", "Watch3,3");

        BY_PRODUCT_TYPE = Collections.unmodifiableMap(map);
    }

    private static void register(
            Map<String, WatchSectionIconProfile> map,
            WatchSectionIconProfile profile,
            String... productTypes) {
        for (String productType : productTypes) {
            map.put(productType.toLowerCase(Locale.ROOT), profile);
        }
    }

    private final String profileId;
    private final List<VariantSpec> variants;

    private WatchSectionIconProfile(String profileId, List<VariantSpec> variants) {
        this.profileId = Objects.requireNonNull(profileId, "profileId");
        this.variants = List.copyOf(variants);
    }

    /**
     * Resolves the icon profile for the given Watch {@code productType}.
     * Null, blank, or unrecognized values fall back to {@link #ULTRA_49MM},
     * matching iOS 26.2 {@code NanoRegistry} default {@code NRDeviceSize = 7}.
     */
    public static WatchSectionIconProfile forProductType(String productType) {
        if (productType == null) {
            return ULTRA_49MM;
        }
        String normalized = productType.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return ULTRA_49MM;
        }
        return BY_PRODUCT_TYPE.getOrDefault(normalized, ULTRA_49MM);
    }

    /** Stable identifier for cache keying and icon hash invalidation. */
    public String profileId() {
        return profileId;
    }

    /** Ordered list of {@code BLTPBSectionIconVariant} format/dimension targets. */
    public List<VariantSpec> variants() {
        return variants;
    }

    /**
     * Compact variant target suitable for bulletin-level subordinate contact/sender avatars
     * ({@code BLTPBBulletin.icon} tag 51 + {@code hasSubordinateIcon} tag 62).
     */
    public VariantSpec subordinateIconVariant() {
        return variants.get(variants.size() - 1);
    }

    /** Always {@code false} so watchOS {@code Carousel} applies the native Apple squircle mask. */
    public boolean precomposed() {
        return false;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WatchSectionIconProfile other)) return false;
        return profileId.equals(other.profileId) && variants.equals(other.variants);
    }

    @Override
    public int hashCode() {
        return Objects.hash(profileId, variants);
    }

    @Override
    public String toString() {
        return "WatchSectionIconProfile{profileId='" + profileId + "', variants=" + variants + "}";
    }
}
