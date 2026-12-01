package dev.applewatchandroid.bridge;

import java.time.ZoneId;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

/**
 * End-to-end pure Health observation summarizer combining {@link HealthSampleDeduplicator}
 * and {@link HealthSleepAggregator}.
 *
 * <p>Shared cleanly between Android ({@code HealthObservationDatabase}) and desktop
 * ({@code LinuxHealthController}). All logging helpers strictly withhold measurement values,
 * timestamps, and UUIDs.</p>
 */
final class HealthObservationSummary {
    record Snapshot(
            int uniqueSamples,
            int uniqueQuantity,
            int uniqueCategory,
            int unrecognizedSamples,
            int storedRowDuplicates,
            int sleepRowDuplicates,
            int storedVersionedSamples,
            int sleepVersionedSamples,
            int tombstones,
            Map<Long, Integer> tombstoneTypes,
            int tombstoneSleepRows,
            int retiredStoredSamples,
            int retiredSleepSamples,
            Map<Long, Integer> activeCountsByCode,
            HealthSleepAggregator.SleepSessionSummary sleep
    ) {
        /** Privacy-safe diagnostic projection line: counts and presence flags only. */
        String toLogLine() {
            return "HEALTH measurement projection: samples=" + uniqueSamples
                    + " uniqueQuantity=" + uniqueQuantity
                    + " uniqueCategory=" + uniqueCategory
                    + " " + sleep.toDiagnosticFields()
                    + " storedRowDuplicates=" + storedRowDuplicates
                    + " sleepRowDuplicates=" + sleepRowDuplicates
                    + " storedVersionedSamples=" + storedVersionedSamples
                    + " sleepVersionedSamples=" + sleepVersionedSamples
                    + " tombstones=" + tombstones
                    + " tombstoneTypes=" + tombstoneTypes
                    + " tombstoneSleepRows=" + tombstoneSleepRows
                    + " retiredStoredSamples=" + retiredStoredSamples
                    + " retiredSleepSamples=" + retiredSleepSamples
                    + " unrecognizedSamples=" + unrecognizedSamples
                    + "; measurement values go only to authorized local consumers; values/UUIDs logged=false.";
        }

        @Override
        public String toString() {
            return "Health observation summary (values withheld)";
        }
    }

    static final class Builder {
        private final String build;
        private final ZoneId zone;
        private final HealthSampleDeduplicator deduplicator = new HealthSampleDeduplicator();
        private int unrecognizedSamples = 0;

        Builder(String build, ZoneId zone) {
            this.build = build;
            this.zone = zone == null ? ZoneId.of("UTC") : zone;
        }

        void accept(HealthObservationRecord record) {
            if (record == null) return;
            String kind = record.kind();
            NativeHealthObjectCodec.SampleHeader header = record.header();
            if (header == null || header.uuid() == null) return;

            if ("DELETED".equals(kind)) {
                deduplicator.addDeleted(header.uuid(), header.dataType());
                return;
            }
            if (!"QUANTITY".equals(kind) && !"CATEGORY".equals(kind)) {
                return;
            }
            NativeHealthTypeCatalog.Definition definition = record.definition(build);
            if (definition == null) {
                unrecognizedSamples++;
                return;
            }
            if (!header.structurallyComplete()) {
                return;
            }
            if ("QUANTITY".equals(kind)) {
                deduplicator.addQuantity(
                        header.uuid(), header.dataType(),
                        header.startReferenceSeconds(), header.endReferenceSeconds(),
                        record.canonicalValue(), record.originalValue(), record.originalUnit());
            } else {
                deduplicator.addCategory(
                        header.uuid(), header.dataType(),
                        header.startReferenceSeconds(), header.endReferenceSeconds(),
                        record.categoryValue());
            }
        }

        void addQuantity(UUID uuid, long dataType, double startRefSec, double endRefSec,
                         Double canonicalValue, Double originalValue, String originalUnit) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, dataType);
            if (def == null || !def.quantity()) {
                unrecognizedSamples++;
                return;
            }
            deduplicator.addQuantity(uuid, dataType, startRefSec, endRefSec,
                    canonicalValue, originalValue, originalUnit);
        }

        void addCategory(UUID uuid, long dataType, double startRefSec, double endRefSec, Long categoryValue) {
            NativeHealthTypeCatalog.Definition def = NativeHealthTypeCatalog.lookup(build, dataType);
            if (def == null || !def.category()) {
                unrecognizedSamples++;
                return;
            }
            deduplicator.addCategory(uuid, dataType, startRefSec, endRefSec, categoryValue);
        }

        void addDeleted(UUID uuid, Long dataType) {
            deduplicator.addDeleted(uuid, dataType);
        }

        Snapshot build() {
            HealthSampleDeduplicator.Result dedup = deduplicator.finish();
            HealthSleepAggregator.SleepSessionSummary sleep =
                    HealthSleepAggregator.aggregate(dedup.sleepCategories(), zone);
            return new Snapshot(
                    dedup.uniqueActiveSamples(),
                    dedup.quantities().size(),
                    dedup.categories().size(),
                    unrecognizedSamples,
                    dedup.storedRowDuplicates(),
                    dedup.sleepRowDuplicates(),
                    dedup.storedVersionedSamples(),
                    dedup.sleepVersionedSamples(),
                    dedup.tombstones(),
                    Collections.unmodifiableMap(dedup.tombstoneTypes()),
                    dedup.tombstoneSleepRows(),
                    dedup.retiredStoredSamples(),
                    dedup.retiredSleepSamples(),
                    Collections.unmodifiableMap(dedup.activeCountsByCode()),
                    sleep
            );
        }
    }

    private HealthObservationSummary() { }
}
