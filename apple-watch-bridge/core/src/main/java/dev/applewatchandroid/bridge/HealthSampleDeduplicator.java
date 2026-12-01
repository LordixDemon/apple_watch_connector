package dev.applewatchandroid.bridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Pure UUID-based Health sample deduplicator and type-agnostic tombstone retirer.
 *
 * <p>HealthKit sync uses delete-then-insert semantics rather than sample version history:
 * a sample UUID may arrive multiple times across sync batches (often ~2.4x duplicate rows),
 * and re-scored or removed samples are retired by {@code HDCodableDeletedSample} tombstones
 * (including entity 19). Because callers such as SQLite cursors may visit {@code CATEGORY}
 * rows before {@code DELETED} rows, tombstone retirement is applied in {@link #finish()}
 * across the entire accumulated pass.</p>
 */
final class HealthSampleDeduplicator {
    record QuantityObservation(UUID uuid, long dataType, double startReferenceSeconds,
                               double endReferenceSeconds, Double canonicalValue,
                               Double originalValue, String originalUnit, int arrivalIndex) {
        @Override public String toString() { return "Health quantity observation (values withheld)"; }
    }

    record CategoryObservation(UUID uuid, long dataType, double startReferenceSeconds,
                               double endReferenceSeconds, Long categoryValue, int arrivalIndex) {
        @Override public String toString() { return "Health category observation (values withheld)"; }
    }

    record Result(
            List<QuantityObservation> quantities,
            List<CategoryObservation> categories,
            List<CategoryObservation> sleepCategories,
            Set<UUID> tombstonedUuids,
            int storedRowDuplicates,
            int sleepRowDuplicates,
            int storedVersionedSamples,
            int sleepVersionedSamples,
            int tombstones,
            Map<Long, Integer> tombstoneTypes,
            int tombstoneSleepRows,
            int retiredStoredSamples,
            int retiredSleepSamples,
            Map<Long, Integer> activeCountsByCode
    ) {
        int uniqueActiveSamples() {
            return quantities.size() + categories.size();
        }

        @Override
        public String toString() {
            return "Health deduplication result (values withheld)";
        }
    }

    private final Map<UUID, QuantityObservation> quantities = new LinkedHashMap<>();
    private final Map<UUID, CategoryObservation> categories = new LinkedHashMap<>();
    private final Set<UUID> tombstones = new LinkedHashSet<>();
    private final Map<Long, Integer> tombstoneTypes = new TreeMap<>();
    private int arrivalCounter = 0;
    private int storedRowDuplicates = 0;
    private int sleepRowDuplicates = 0;
    private int storedVersionedSamples = 0;
    private int sleepVersionedSamples = 0;
    private int tombstoneRecords = 0;
    private int tombstoneSleepRows = 0;

    void addQuantity(UUID uuid, long dataType, double startRefSec, double endRefSec,
                     Double canonicalValue, Double originalValue, String originalUnit) {
        if (uuid == null || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        QuantityObservation existing = quantities.get(uuid);
        if (existing != null) {
            storedRowDuplicates++;
            if (isQuantityDistinct(existing, dataType, startRefSec, endRefSec, canonicalValue, originalValue, originalUnit)) {
                storedVersionedSamples++;
            }
            return;
        }
        quantities.put(uuid, new QuantityObservation(
                uuid, dataType, startRefSec, endRefSec, canonicalValue, originalValue, originalUnit, arrivalCounter++));
    }

    void addCategory(UUID uuid, long dataType, double startRefSec, double endRefSec, Long categoryValue) {
        if (uuid == null || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        boolean isSleep = dataType == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE;
        CategoryObservation existing = categories.get(uuid);
        if (existing != null) {
            storedRowDuplicates++;
            if (isSleep) sleepRowDuplicates++;
            if (isCategoryDistinct(existing, dataType, startRefSec, endRefSec, categoryValue)) {
                storedVersionedSamples++;
                if (isSleep) sleepVersionedSamples++;
            }
            return;
        }
        categories.put(uuid, new CategoryObservation(
                uuid, dataType, startRefSec, endRefSec, categoryValue, arrivalCounter++));
    }

    void addDeleted(UUID uuid, Long dataType) {
        if (uuid == null) return;
        tombstoneRecords++;
        tombstones.add(uuid);
        if (dataType != null) {
            tombstoneTypes.merge(dataType, 1, Integer::sum);
            if (dataType == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) {
                tombstoneSleepRows++;
            }
        }
    }

    Result finish() {
        List<QuantityObservation> activeQuantities = new ArrayList<>(quantities.size());
        List<CategoryObservation> activeCategories = new ArrayList<>(categories.size());
        List<CategoryObservation> activeSleep = new ArrayList<>();
        Map<Long, Integer> countsByCode = new TreeMap<>();
        int retiredStored = 0;
        int retiredSleep = 0;

        for (QuantityObservation item : quantities.values()) {
            if (tombstones.contains(item.uuid())) {
                retiredStored++;
                continue;
            }
            activeQuantities.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }
        for (CategoryObservation item : categories.values()) {
            if (tombstones.contains(item.uuid())) {
                retiredStored++;
                if (item.dataType() == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) {
                    retiredSleep++;
                }
                continue;
            }
            activeCategories.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
            if (item.dataType() == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) {
                activeSleep.add(item);
            }
        }

        return new Result(
                Collections.unmodifiableList(activeQuantities),
                Collections.unmodifiableList(activeCategories),
                Collections.unmodifiableList(activeSleep),
                Collections.unmodifiableSet(new LinkedHashSet<>(tombstones)),
                storedRowDuplicates,
                sleepRowDuplicates,
                storedVersionedSamples,
                sleepVersionedSamples,
                tombstoneRecords,
                Collections.unmodifiableMap(new TreeMap<>(tombstoneTypes)),
                tombstoneSleepRows,
                retiredStored,
                retiredSleep,
                Collections.unmodifiableMap(countsByCode)
        );
    }

    private static boolean isQuantityDistinct(QuantityObservation existing, long dataType,
                                              double startRefSec, double endRefSec,
                                              Double canonicalValue, Double originalValue, String originalUnit) {
        return existing.dataType() != dataType
                || Double.compare(existing.startReferenceSeconds(), startRefSec) != 0
                || Double.compare(existing.endReferenceSeconds(), endRefSec) != 0
                || !doubleEquals(existing.canonicalValue(), canonicalValue)
                || !doubleEquals(existing.originalValue(), originalValue)
                || !Objects.equals(existing.originalUnit(), originalUnit);
    }

    private static boolean isCategoryDistinct(CategoryObservation existing, long dataType,
                                              double startRefSec, double endRefSec, Long categoryValue) {
        return existing.dataType() != dataType
                || Double.compare(existing.startReferenceSeconds(), startRefSec) != 0
                || Double.compare(existing.endReferenceSeconds(), endRefSec) != 0
                || !Objects.equals(existing.categoryValue(), categoryValue);
    }

    private static boolean doubleEquals(Double a, Double b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return Double.compare(a, b) == 0;
    }
}
