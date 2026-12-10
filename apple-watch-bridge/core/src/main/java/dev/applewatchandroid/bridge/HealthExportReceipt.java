package dev.applewatchandroid.bridge;

import java.util.UUID;

/** Version reservation for a write-only Health Connect upsert. */
record HealthExportReceipt(String digest, long version, boolean committed) {
    static String clientId(UUID pair, UUID sample) {
        return "apple-watch/" + pair + "/" + sample;
    }

    static HealthExportReceipt reserve(HealthExportReceipt previous, String digest, long now) {
        if (previous != null && digest.equals(previous.digest)) return previous;
        // The fork incremented from one. Use a higher version even if its receipt DB is absent.
        long floor = Math.max(1_000_000_000_000L, now);
        return new HealthExportReceipt(digest,
                previous == null ? floor : Math.max(floor, Math.addExact(previous.version, 1)), false);
    }
}
