package dev.applewatchandroid.bridge;

/** Binds authenticated Watch properties to selected discovery or sealed pair identity. */
final class WatchPairingIdentity {
    private final String expectedProductType;
    private String authenticatedProductType;
    private String authenticatedModelNumber;
    private long authenticatedChipId;
    private boolean authenticated;

    WatchPairingIdentity(WatchSetupMetadataCodec.ExtendedMetadata metadata) {
        this(metadata == null ? null : metadata.productType());
    }

    WatchPairingIdentity(String productType) {
        validateProductType(productType);
        expectedProductType = productType;
    }

    private WatchPairingIdentity() {
        expectedProductType = null;
    }

    static WatchPairingIdentity deferredLegacyS3() {
        return new WatchPairingIdentity();
    }

    private static boolean isValidProductType(String productType) {
        if (productType == null || !productType.matches("Watch[1-9][0-9]*,(0|[1-9][0-9]*)")) {
            return false;
        }
        String[] versions = productType.substring(5).split(",");
        return Integer.parseInt(versions[0]) <= 127 && Integer.parseInt(versions[1]) <= 127;
    }

    private static void validateProductType(String productType) {
        if (productType == null || !productType.matches("Watch[1-9][0-9]*,(0|[1-9][0-9]*)")) {
            throw new IllegalArgumentException("Watch product identity is absent or malformed");
        }
        String[] versions = productType.substring(5).split(",");
        if (Integer.parseInt(versions[0]) > 127 || Integer.parseInt(versions[1]) > 127) {
            throw new IllegalArgumentException("Watch product identity exceeds the setup wire width");
        }
    }

    String authenticatedProductType() {
        return authenticatedProductType != null ? authenticatedProductType : expectedProductType;
    }

    /** The caller supplies properties only from this generation's authenticated Class C lane. */
    boolean acceptSnapshot(String productType, String modelNumber, long chipId) {
        if (!isValidProductType(productType)
                || (expectedProductType != null && !expectedProductType.equals(productType))
                || (authenticatedProductType != null && !authenticatedProductType.equals(productType))
                || modelNumber == null || modelNumber.isBlank()
                || chipId <= 0 || chipId > 0xffff_ffffL
                || (authenticated && (chipId != authenticatedChipId
                    || !authenticatedModelNumber.equals(modelNumber)))) {
            return false;
        }
        authenticatedProductType = productType;
        authenticatedModelNumber = modelNumber;
        authenticatedChipId = chipId;
        authenticated = true;
        return true;
    }
}
