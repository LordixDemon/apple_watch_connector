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
 * <p>Covers quantities, categories (including sleep), workouts, activity caches, ECG recordings,
 * workout GPS location series, and tombstones across any visit order.</p>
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

    record WorkoutObservation(UUID uuid, long dataType, double startReferenceSeconds,
                              double endReferenceSeconds, Long activityType, String activityLabel,
                              Double durationSeconds, Double totalEnergyBurnedKcal,
                              Double totalDistanceMeters, Double totalBasalEnergyBurnedKcal,
                              Double totalSwimmingStrokeCount, Double totalFlightsClimbed,
                              int arrivalIndex) {
        @Override public String toString() { return "Health workout observation (values withheld)"; }
    }

    record ActivityCacheObservation(UUID uuid, long dataType, double startReferenceSeconds,
                                    double endReferenceSeconds, String dateIso,
                                    Double energyBurnedKcal, Double energyBurnedGoalKcal,
                                    Double briskMinutes, Double briskMinutesGoal,
                                    Double activeHours, Double activeHoursGoal,
                                    Double moveMinutes, Double moveMinutesGoal,
                                    Long stepCount, Double walkingAndRunningDistanceMeters,
                                    Long flightsClimbed, boolean paused, int arrivalIndex) {
        @Override public String toString() { return "Health activity cache observation (values withheld)"; }
    }

    record EcgObservation(UUID uuid, long dataType, double startReferenceSeconds,
                          double endReferenceSeconds, int classificationCode,
                          String classificationLabel, Double averageHeartRateBpm,
                          int symptomsStatus, double samplingFrequencyHz,
                          int totalVoltageSamples, float[] waveformPreviewUv, int arrivalIndex) {
        @Override public String toString() { return "Health ECG observation (values withheld)"; }
    }

    record RouteObservation(UUID uuid, long dataType, double startReferenceSeconds,
                            double endReferenceSeconds, int totalPoints,
                            Double elevationGainMeters, Double minAltitudeMeters,
                            Double maxAltitudeMeters,
                            List<NativeHealthLocationSeriesCodec.RoutePoint> points,
                            int arrivalIndex) {
        @Override public String toString() { return "Health route observation (values withheld)"; }
    }

    record Result(
            List<QuantityObservation> quantities,
            List<CategoryObservation> categories,
            List<CategoryObservation> sleepCategories,
            List<WorkoutObservation> workouts,
            List<ActivityCacheObservation> activityCaches,
            List<EcgObservation> ecgSamples,
            List<RouteObservation> routes,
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
            return quantities.size() + categories.size() + workouts.size()
                    + activityCaches.size() + ecgSamples.size() + routes.size();
        }

        @Override
        public String toString() {
            return "Health deduplication result (values withheld)";
        }
    }

    private final Map<UUID, QuantityObservation> quantities = new LinkedHashMap<>();
    private final Map<UUID, CategoryObservation> categories = new LinkedHashMap<>();
    private final Map<UUID, WorkoutObservation> workouts = new LinkedHashMap<>();
    private final Map<UUID, ActivityCacheObservation> activityCaches = new LinkedHashMap<>();
    private final Map<UUID, EcgObservation> ecgSamples = new LinkedHashMap<>();
    private final Map<UUID, RouteObservation> routes = new LinkedHashMap<>();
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

    void addWorkout(UUID uuid, long dataType, double startRefSec, double endRefSec,
                    Long activityType, String activityLabel, Double durationSeconds,
                    Double totalEnergyBurnedKcal, Double totalDistanceMeters,
                    Double totalBasalEnergyBurnedKcal) {
        addWorkout(uuid, dataType, startRefSec, endRefSec, activityType, activityLabel,
                durationSeconds, totalEnergyBurnedKcal, totalDistanceMeters,
                totalBasalEnergyBurnedKcal, null, null);
    }

    void addWorkout(UUID uuid, long dataType, double startRefSec, double endRefSec,
                    Long activityType, String activityLabel, Double durationSeconds,
                    Double totalEnergyBurnedKcal, Double totalDistanceMeters,
                    Double totalBasalEnergyBurnedKcal, Double totalSwimmingStrokeCount,
                    Double totalFlightsClimbed) {
        if (uuid == null || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        WorkoutObservation existing = workouts.get(uuid);
        if (existing != null) {
            storedRowDuplicates++;
            if (isWorkoutDistinct(existing, dataType, startRefSec, endRefSec, activityType,
                    activityLabel, durationSeconds, totalEnergyBurnedKcal, totalDistanceMeters,
                    totalBasalEnergyBurnedKcal, totalSwimmingStrokeCount, totalFlightsClimbed)) {
                storedVersionedSamples++;
            }
            return;
        }
        workouts.put(uuid, new WorkoutObservation(
                uuid, dataType, startRefSec, endRefSec, activityType, activityLabel,
                durationSeconds, totalEnergyBurnedKcal, totalDistanceMeters,
                totalBasalEnergyBurnedKcal, totalSwimmingStrokeCount, totalFlightsClimbed,
                arrivalCounter++));
    }

    void addActivityCache(UUID uuid, long dataType, double startRefSec, double endRefSec, String dateIso,
                          Double energyBurnedKcal, Double energyBurnedGoalKcal,
                          Double briskMinutes, Double briskMinutesGoal,
                          Double activeHours, Double activeHoursGoal,
                          Double moveMinutes, Double moveMinutesGoal,
                          Long stepCount, Double walkingAndRunningDistanceMeters,
                          Long flightsClimbed, boolean paused) {
        if (uuid == null || dateIso == null || dateIso.isBlank()
                || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        ActivityCacheObservation existing = activityCaches.get(uuid);
        if (existing != null) {
            storedRowDuplicates++;
            // ActivityCache updates in place throughout the day with fresher progress; keep newer endRef.
            if (endRefSec >= existing.endReferenceSeconds()) {
                activityCaches.put(uuid, new ActivityCacheObservation(
                        uuid, dataType, startRefSec, endRefSec, dateIso,
                        energyBurnedKcal, energyBurnedGoalKcal,
                        briskMinutes, briskMinutesGoal,
                        activeHours, activeHoursGoal,
                        moveMinutes, moveMinutesGoal,
                        stepCount, walkingAndRunningDistanceMeters,
                        flightsClimbed, paused, existing.arrivalIndex()));
            }
            return;
        }
        activityCaches.put(uuid, new ActivityCacheObservation(
                uuid, dataType, startRefSec, endRefSec, dateIso,
                energyBurnedKcal, energyBurnedGoalKcal,
                briskMinutes, briskMinutesGoal,
                activeHours, activeHoursGoal,
                moveMinutes, moveMinutesGoal,
                stepCount, walkingAndRunningDistanceMeters,
                flightsClimbed, paused, arrivalCounter++));
    }

    void addEcg(UUID uuid, long dataType, double startRefSec, double endRefSec,
                int classificationCode, String classificationLabel, Double averageHeartRateBpm,
                int symptomsStatus, double samplingFrequencyHz, int totalVoltageSamples,
                float[] waveformPreviewUv) {
        if (uuid == null || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        if (ecgSamples.containsKey(uuid)) {
            storedRowDuplicates++;
            return;
        }
        ecgSamples.put(uuid, new EcgObservation(
                uuid, dataType, startRefSec, endRefSec, classificationCode,
                classificationLabel, averageHeartRateBpm, symptomsStatus,
                samplingFrequencyHz, totalVoltageSamples,
                waveformPreviewUv == null ? new float[0] : waveformPreviewUv.clone(),
                arrivalCounter++));
    }

    void addRoute(UUID uuid, long dataType, double startRefSec, double endRefSec,
                  int totalPoints, Double elevationGainMeters, Double minAltitudeMeters,
                  Double maxAltitudeMeters, List<NativeHealthLocationSeriesCodec.RoutePoint> points) {
        if (uuid == null || points == null || points.isEmpty()
                || !Double.isFinite(startRefSec) || !Double.isFinite(endRefSec) || startRefSec > endRefSec) {
            return;
        }
        RouteObservation existing = routes.get(uuid);
        if (existing != null) {
            storedRowDuplicates++;
            if (points.size() > existing.points().size()) {
                routes.put(uuid, new RouteObservation(
                        uuid, dataType, startRefSec, endRefSec, totalPoints,
                        elevationGainMeters, minAltitudeMeters, maxAltitudeMeters,
                        List.copyOf(points), existing.arrivalIndex()));
            }
            return;
        }
        routes.put(uuid, new RouteObservation(
                uuid, dataType, startRefSec, endRefSec, totalPoints,
                elevationGainMeters, minAltitudeMeters, maxAltitudeMeters,
                List.copyOf(points), arrivalCounter++));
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
        List<WorkoutObservation> activeWorkouts = new ArrayList<>(workouts.size());
        List<ActivityCacheObservation> activeCaches = new ArrayList<>(activityCaches.size());
        List<EcgObservation> activeEcgs = new ArrayList<>(ecgSamples.size());
        List<RouteObservation> activeRoutes = new ArrayList<>(routes.size());
        Map<Long, Integer> countsByCode = new TreeMap<>();
        int retiredStored = 0;
        int retiredSleep = 0;

        for (QuantityObservation item : quantities.values()) {
            if (tombstones.contains(item.uuid())) { retiredStored++; continue; }
            activeQuantities.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }
        for (CategoryObservation item : categories.values()) {
            if (tombstones.contains(item.uuid())) {
                retiredStored++;
                if (item.dataType() == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) retiredSleep++;
                continue;
            }
            activeCategories.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
            if (item.dataType() == NativeHealthSleepCatalog.SLEEP_ANALYSIS_TYPE_CODE) activeSleep.add(item);
        }
        for (WorkoutObservation item : workouts.values()) {
            if (tombstones.contains(item.uuid())) { retiredStored++; continue; }
            activeWorkouts.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }
        for (ActivityCacheObservation item : activityCaches.values()) {
            if (tombstones.contains(item.uuid())) { retiredStored++; continue; }
            activeCaches.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }
        for (EcgObservation item : ecgSamples.values()) {
            if (tombstones.contains(item.uuid())) { retiredStored++; continue; }
            activeEcgs.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }
        for (RouteObservation item : routes.values()) {
            if (tombstones.contains(item.uuid())) { retiredStored++; continue; }
            activeRoutes.add(item);
            countsByCode.merge(item.dataType(), 1, Integer::sum);
        }

        return new Result(
                Collections.unmodifiableList(activeQuantities),
                Collections.unmodifiableList(activeCategories),
                Collections.unmodifiableList(activeSleep),
                Collections.unmodifiableList(activeWorkouts),
                Collections.unmodifiableList(activeCaches),
                Collections.unmodifiableList(activeEcgs),
                Collections.unmodifiableList(activeRoutes),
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

    private static boolean isWorkoutDistinct(WorkoutObservation existing, long dataType,
                                             double startRefSec, double endRefSec,
                                             Long activityType, String activityLabel,
                                             Double durationSeconds, Double totalEnergyBurnedKcal,
                                             Double totalDistanceMeters, Double totalBasalEnergyBurnedKcal,
                                             Double totalSwimmingStrokeCount, Double totalFlightsClimbed) {
        return existing.dataType() != dataType
                || Double.compare(existing.startReferenceSeconds(), startRefSec) != 0
                || Double.compare(existing.endReferenceSeconds(), endRefSec) != 0
                || !Objects.equals(existing.activityType(), activityType)
                || !Objects.equals(existing.activityLabel(), activityLabel)
                || !doubleEquals(existing.durationSeconds(), durationSeconds)
                || !doubleEquals(existing.totalEnergyBurnedKcal(), totalEnergyBurnedKcal)
                || !doubleEquals(existing.totalDistanceMeters(), totalDistanceMeters)
                || !doubleEquals(existing.totalBasalEnergyBurnedKcal(), totalBasalEnergyBurnedKcal)
                || !doubleEquals(existing.totalSwimmingStrokeCount(), totalSwimmingStrokeCount)
                || !doubleEquals(existing.totalFlightsClimbed(), totalFlightsClimbed);
    }

    private static boolean doubleEquals(Double a, Double b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return Double.compare(a, b) == 0;
    }
}
