package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Recorded workouts and sleep sessions, using the fork's stable sleep identifier. */
final class HealthSessionProjection {
    record Workout(UUID id, long start, long end, long activity, Boolean indoor, Integer swimmingLocationType) {
        Workout(UUID id, long start, long end, long activity) {
            this(id, start, end, activity, null, null);
        }

        @Override public String toString() { return "Watch workout (values withheld)"; }
    }

    record Stage(UUID id, long start, long end, int value) {
        @Override public String toString() { return "Watch sleep stage (values withheld)"; }
    }

    record Sleep(UUID id, long start, long end, List<Stage> stages, List<UUID> sourceIds) {
        @Override public String toString() { return "Watch sleep period (values withheld)"; }
    }

    record Mindfulness(UUID id, long start, long end) {
        @Override public String toString() { return "Watch mindfulness session (values withheld)"; }
    }

    static final int FLOW_UNKNOWN = 0;
    static final int FLOW_LIGHT = 1;
    static final int FLOW_MEDIUM = 2;
    static final int FLOW_HEAVY = 3;

    record MenstruationFlow(UUID id, long time, int flow) {
        @Override public String toString() { return "Watch menstruation flow (values withheld)"; }
    }

    private final String build;
    private final long now;
    private final Map<UUID, Workout> workouts = new HashMap<>();
    private final Map<UUID, Stage> stages = new HashMap<>();
    private final Map<UUID, Mindfulness> mindfulness = new HashMap<>();
    private final Map<UUID, MenstruationFlow> menstruationFlows = new HashMap<>();
    private final Set<UUID> seen = new HashSet<>();

    HealthSessionProjection(String build, long now) {
        this.build = build;
        this.now = now;
    }

    void add(HealthObservationRecord record) {
        String kind = record.kind();
        if (!"WORKOUT".equals(kind) && !"CATEGORY".equals(kind) && !"DELETED".equals(kind)) return;
        var header = record.header();
        UUID id = header.uuid();
        if (!seen.add(id) || "DELETED".equals(kind)) {
            workouts.remove(id);
            stages.remove(id);
            mindfulness.remove(id);
            menstruationFlows.remove(id);
            return;
        }
        var definition = record.definition(build);
        if (definition == null) return;
        long start = HealthSampleProjection.unixMillis(header.startReferenceSeconds());
        long end = HealthSampleProjection.unixMillis(header.endReferenceSeconds());
        if (start < 978307200000L || end < start || end > now + 300_000) return;
        if ("HKCategoryTypeIdentifierMenstrualFlow".equals(definition.identifier())) {
            // Apple HKCategoryValueVaginalBleeding: 1=unspecified, 2=light, 3=medium, 4=heavy; 5=none is strictly skipped.
            Long value = record.categoryValue();
            if (value != null && value >= 1L && value <= 4L) {
                menstruationFlows.put(id, new MenstruationFlow(id, start, (int) (value - 1L)));
            }
            return;
        }
        if (end <= start) return;
        if ("WORKOUT".equals(kind)) {
            var workout = record.workoutSummary();
            if (workout == null || workout.activityType() == null) return;
            long type = workout.activityType();
            if (type > 0 && type <= 3000) {
                workouts.put(id, new Workout(id, start, end, type, workout.indoor(), workout.swimmingLocationType()));
            }
        } else if ("HKCategoryTypeIdentifierSleepAnalysis".equals(definition.identifier())) {
            Long stage = record.categoryValue();
            if (stage != null && stage >= 0 && stage <= 5) stages.put(id, new Stage(id, start, end, stage.intValue()));
        } else if ("HKCategoryTypeIdentifierMindfulSession".equals(definition.identifier())) {
            Long value = record.categoryValue();
            if (value == null || value == 0L) mindfulness.put(id, new Mindfulness(id, start, end));
        }
    }

    List<Mindfulness> mindfulness() {
        var ordered = new ArrayList<>(mindfulness.values());
        ordered.sort(Comparator.comparingLong(Mindfulness::end).thenComparing(Mindfulness::id));
        return List.copyOf(ordered);
    }

    List<MenstruationFlow> menstruationFlows() {
        var ordered = new ArrayList<>(menstruationFlows.values());
        ordered.sort(Comparator.comparingLong(MenstruationFlow::time).thenComparing(MenstruationFlow::id));
        return List.copyOf(ordered);
    }

    List<Workout> workouts() {
        var ordered = new ArrayList<>(workouts.values());
        ordered.sort(Comparator.comparingLong(Workout::end).thenComparing(Workout::id));
        return List.copyOf(ordered);
    }

    List<Sleep> sleep() {
        var ordered = new ArrayList<>(stages.values());
        ordered.sort(Comparator.comparingLong(Stage::start).thenComparing(Stage::id));
        var result = new ArrayList<Sleep>();
        var group = new ArrayList<Stage>();
        long end = 0;
        for (var stage : ordered) {
            if (!group.isEmpty() && stage.start > end) {
                addSleep(result, group);
                group.clear();
            }
            group.add(stage);
            end = Math.max(end, stage.end);
        }
        addSleep(result, group);
        return List.copyOf(result);
    }

    static UUID exportIdentity(Sleep sleep, UUID previousId, Set<UUID> previousSources) {
        if (previousId == null) return sleep.id();
        return new HashSet<>(sleep.sourceIds()).containsAll(previousSources) ? previousId : null;
    }

    private static void addSleep(List<Sleep> result, List<Stage> group) {
        // In-bed intervals supply boundaries but never imply the wearer was asleep.
        var sleeping = group.stream().filter(stage -> stage.value == 1 || stage.value >= 3).findFirst();
        if (sleeping.isEmpty()) return;
        var boundaries = new TreeMap<Long, int[]>();
        for (var stage : group) {
            boundaries.computeIfAbsent(stage.start, ignored -> new int[6])[stage.value]++;
            boundaries.computeIfAbsent(stage.end, ignored -> new int[6])[stage.value]--;
        }
        UUID firstSleeping = sleeping.get().id;
        var mapped = new ArrayList<Stage>();
        int[] active = new int[6];
        long last = boundaries.firstKey();
        for (var boundary : boundaries.entrySet()) {
            long end = boundary.getKey();
            if (last < end) {
                int value = unambiguousStage(active);
                if (value != 0) mapped.add(new Stage(firstSleeping, last, end, value));
            }
            int[] delta = boundary.getValue();
            for (int i = 0; i < active.length; i++) active[i] += delta[i];
            last = end;
        }
        if (mapped.stream().noneMatch(stage -> stage.value == 1 || stage.value >= 3)) return;
        UUID id = UUID.nameUUIDFromBytes(("AppleWatchSleepV1/" + firstSleeping).getBytes(StandardCharsets.US_ASCII));
        var sourceIds = new ArrayList<UUID>(group.size());
        for (var stage : group) sourceIds.add(stage.id);
        result.add(new Sleep(id, boundaries.firstKey(), boundaries.lastKey(), List.copyOf(mapped), List.copyOf(sourceIds)));
    }

    private static int unambiguousStage(int[] active) {
        boolean specific = active[3] > 0 || active[4] > 0 || active[5] > 0;
        int value = 0;
        for (int i = specific ? 2 : 1; i < active.length; i++) {
            if (active[i] == 0) continue;
            if (value != 0) return 0;
            value = i;
        }
        return value;
    }
}
