package dev.applewatchandroid.bridge;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Zero-dependency, strictly bounded JSON serializer for {@link HealthDashboardProjector.Snapshot}.
 *
 * <p>Guarantees valid UTF-8 JSON within {@link #MAX_JSON_BYTES} (128 KiB), never emits NaN/Infinity,
 * and never serializes raw sample UUIDs or secrets.</p>
 */
final class HealthDashboardJsonCodec {
    static final int MAX_JSON_BYTES = 128 * 1024;

    private HealthDashboardJsonCodec() { }

    static String encode(HealthDashboardProjector.Snapshot snapshot) {
        if (snapshot == null) {
            return "{}";
        }
        int hrCap = snapshot.vitals().heartRateRecentSeries().size();
        int workoutCap = snapshot.workouts().size();
        int routePtCap = NativeHealthLocationSeriesCodec.MAX_ROUTE_POINTS;
        int ecgCap = snapshot.ecgRecords().size();
        int ecgWaveCap = NativeHealthEcgCodec.MAX_PREVIEW_POINTS;
        int segmentCap = snapshot.sleep().segments().size();

        String json = encodeWithLimits(snapshot, hrCap, workoutCap, routePtCap, ecgCap, ecgWaveCap, segmentCap);
        while (json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES
                && (routePtCap > 0 || ecgWaveCap > 0 || hrCap > 0 || workoutCap > 0 || ecgCap > 0 || segmentCap > 0)) {
            if (routePtCap > 40) routePtCap /= 2;
            else if (ecgWaveCap > 100) ecgWaveCap /= 2;
            else if (hrCap > 24) hrCap /= 2;
            else if (workoutCap > 10) workoutCap /= 2;
            else if (ecgCap > 3) ecgCap /= 2;
            else if (segmentCap > 32) segmentCap /= 2;
            else {
                routePtCap = 0;
                ecgWaveCap = 0;
                hrCap = 0;
                workoutCap = Math.max(0, workoutCap / 2);
                ecgCap = Math.max(0, ecgCap / 2);
                segmentCap = Math.max(0, segmentCap / 2);
            }
            json = encodeWithLimits(snapshot, hrCap, workoutCap, routePtCap, ecgCap, ecgWaveCap, segmentCap);
        }
        return json;
    }

    private static String encodeWithLimits(HealthDashboardProjector.Snapshot s,
                                           int hrCap, int workoutCap, int routePtCap,
                                           int ecgCap, int ecgWaveCap, int segmentCap) {
        StringBuilder sb = new StringBuilder(6144);
        HealthDashboardProjector.Meta meta = s.meta();
        sb.append('{');
        sb.append("\"schemaVersion\":").append(meta.schemaVersion()).append(',');
        sb.append("\"generatedAtMs\":").append(meta.generatedAtMs()).append(',');
        sb.append("\"timeZone\":");
        appendJsonString(sb, meta.timeZoneId());
        sb.append(',');
        sb.append("\"peerBuild\":");
        appendJsonString(sb, meta.peerBuild());
        sb.append(',');
        sb.append("\"counts\":{");
        sb.append("\"quantity\":").append(meta.uniqueQuantitySamples()).append(',');
        sb.append("\"category\":").append(meta.uniqueCategorySamples()).append(',');
        sb.append("\"workouts\":").append(meta.uniqueWorkoutSamples()).append(',');
        sb.append("\"activityCaches\":").append(meta.uniqueActivityCaches()).append(',');
        sb.append("\"ecg\":").append(meta.uniqueEcgSamples()).append(',');
        sb.append("\"routes\":").append(meta.uniqueRoutes()).append(',');
        sb.append("\"retired\":").append(meta.retiredSamples()).append(',');
        sb.append("\"tombstones\":").append(meta.totalTombstones()).append(',');
        sb.append("\"unrecognized\":").append(meta.unrecognizedSamples());
        sb.append("},");

        sb.append("\"activity\":");
        appendActivity(sb, s.activity());
        sb.append(',');

        sb.append("\"vitals\":");
        appendVitals(sb, s.vitals(), hrCap);
        sb.append(',');

        sb.append("\"performance\":");
        appendPerformance(sb, s.performance());
        sb.append(',');

        sb.append("\"sleep\":");
        appendSleep(sb, s.sleep(), segmentCap);
        sb.append(',');

        sb.append("\"ecg\":");
        appendEcgs(sb, s.ecgRecords(), ecgCap, ecgWaveCap);
        sb.append(',');

        sb.append("\"workouts\":");
        appendWorkouts(sb, s.workouts(), workoutCap, routePtCap);
        sb.append('}');
        return sb.toString();
    }

    private static void appendActivity(StringBuilder sb, HealthDashboardProjector.ActivitySummary a) {
        sb.append('{');
        sb.append("\"dateIso\":");
        appendJsonString(sb, a.dateIso());
        appendNullableDouble(sb, ",\"activeEnergyKcal\":", a.activeEnergyKcal());
        appendNullableDouble(sb, ",\"basalEnergyKcal\":", a.basalEnergyKcal());
        appendNullableDouble(sb, ",\"exerciseMinutes\":", a.exerciseMinutes());
        appendNullableDouble(sb, ",\"moveTimeMinutes\":", a.moveTimeMinutes());
        appendNullableDouble(sb, ",\"standTimeMinutes\":", a.standTimeMinutes());
        appendNullableInt(sb, ",\"standHours\":", a.standHours());
        sb.append(",\"stoodHourIndices\":[");
        List<Integer> hours = a.stoodHourIndices();
        for (int i = 0; i < hours.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(hours.get(i));
        }
        sb.append(']');
        appendNullableDouble(sb, ",\"steps\":", a.steps());
        appendNullableDouble(sb, ",\"distanceWalkingRunningMeters\":", a.distanceWalkingRunningMeters());
        appendNullableDouble(sb, ",\"distanceCyclingMeters\":", a.distanceCyclingMeters());
        appendNullableDouble(sb, ",\"distanceSwimmingMeters\":", a.distanceSwimmingMeters());
        appendNullableDouble(sb, ",\"flightsClimbed\":", a.flightsClimbed());
        appendNullableDouble(sb, ",\"timeInDaylightMinutes\":", a.timeInDaylightMinutes());
        appendNullableDouble(sb, ",\"mindfulMinutes\":", a.mindfulMinutes());
        appendNullableDouble(sb, ",\"dietaryWaterMl\":", a.dietaryWaterMl());
        appendNullableDouble(sb, ",\"activeEnergyGoalKcal\":", a.activeEnergyGoalKcal());
        appendNullableDouble(sb, ",\"exerciseGoalMinutes\":", a.exerciseGoalMinutes());
        appendNullableInt(sb, ",\"standHourGoal\":", a.standHourGoal());
        appendNullableDouble(sb, ",\"moveTimeGoalMinutes\":", a.moveTimeGoalMinutes());
        appendNullableDouble(sb, ",\"sleepDurationGoalMinutes\":", a.sleepDurationGoalMinutes());
        sb.append(",\"ringsPaused\":").append(a.ringsPaused());
        sb.append(",\"sevenDayTrend\":");
        appendDailyTrend(sb, a.sevenDayTrend());
        sb.append(",\"thirtyDayTrend\":");
        appendDailyTrend(sb, a.thirtyDayTrend());
        sb.append('}');
    }

    private static void appendDailyTrend(StringBuilder sb, List<HealthDashboardProjector.DailyActivity> trend) {
        sb.append('[');
        for (int i = 0; i < trend.size(); i++) {
            if (i > 0) sb.append(',');
            HealthDashboardProjector.DailyActivity d = trend.get(i);
            sb.append("{\"dateIso\":");
            appendJsonString(sb, d.dateIso());
            sb.append(",\"activeEnergyKcal\":");
            appendDouble(sb, d.activeEnergyKcal());
            sb.append(",\"exerciseMinutes\":");
            appendDouble(sb, d.exerciseMinutes());
            sb.append(",\"standHours\":").append(d.standHours());
            sb.append(",\"steps\":");
            appendDouble(sb, d.steps());
            sb.append(",\"distanceMeters\":");
            appendDouble(sb, d.distanceMeters());
            sb.append('}');
        }
        sb.append(']');
    }

    private static void appendVitals(StringBuilder sb, HealthDashboardProjector.VitalsSummary v, int hrCap) {
        sb.append('{');
        sb.append("\"heartRate\":");
        appendTimedValue(sb, v.heartRateLatest());
        appendNullableDouble(sb, ",\"heartRateTodayMin\":", v.heartRateTodayMin());
        appendNullableDouble(sb, ",\"heartRateTodayMax\":", v.heartRateTodayMax());
        appendNullableDouble(sb, ",\"heartRateTodayAvg\":", v.heartRateTodayAvg());
        sb.append(",\"heartRateSeries\":[");
        List<HealthDashboardProjector.TimedValue> series = v.heartRateRecentSeries();
        int start = Math.max(0, series.size() - hrCap);
        for (int i = start; i < series.size(); i++) {
            if (i > start) sb.append(',');
            appendTimedValue(sb, series.get(i));
        }
        sb.append(']');
        appendNamedTimedValue(sb, ",\"restingHeartRateBpm\":", v.restingHeartRateBpm());
        appendNamedTimedValue(sb, ",\"walkingHeartRateAvgBpm\":", v.walkingHeartRateAvgBpm());
        appendNamedTimedValue(sb, ",\"heartRateRecoveryBpm\":", v.heartRateRecoveryBpm());
        appendNamedTimedValue(sb, ",\"hrvSdnnMs\":", v.hrvSdnnMs());
        appendNamedTimedValue(sb, ",\"oxygenSaturationPct\":", v.oxygenSaturationPct());
        appendNullableDouble(sb, ",\"oxygenSaturationTodayMin\":", v.oxygenSaturationTodayMin());
        appendNullableDouble(sb, ",\"oxygenSaturationTodayMax\":", v.oxygenSaturationTodayMax());
        appendNamedTimedValue(sb, ",\"respiratoryRateBpm\":", v.respiratoryRateBpm());
        appendNullableDouble(sb, ",\"respiratoryRateTodayMin\":", v.respiratoryRateTodayMin());
        appendNullableDouble(sb, ",\"respiratoryRateTodayMax\":", v.respiratoryRateTodayMax());
        appendNamedTimedValue(sb, ",\"wristTemperatureC\":", v.wristTemperatureC());
        appendNamedTimedValue(sb, ",\"bodyTemperatureC\":", v.bodyTemperatureC());
        appendNamedTimedValue(sb, ",\"vo2Max\":", v.vo2Max());
        appendNamedTimedValue(sb, ",\"bloodPressureSystolicMmHg\":", v.bloodPressureSystolicMmHg());
        appendNamedTimedValue(sb, ",\"bloodPressureDiastolicMmHg\":", v.bloodPressureDiastolicMmHg());
        appendNamedTimedValue(sb, ",\"breathingDisturbances\":", v.breathingDisturbances());
        appendNamedTimedValue(sb, ",\"environmentalAudioDb\":", v.environmentalAudioDb());
        appendNamedTimedValue(sb, ",\"headphoneAudioDb\":", v.headphoneAudioDb());
        appendNamedTimedValue(sb, ",\"bodyMassKg\":", v.bodyMassKg());
        appendNamedTimedValue(sb, ",\"heightM\":", v.heightM());
        appendNamedTimedValue(sb, ",\"bmi\":", v.bmi());
        appendNamedTimedValue(sb, ",\"bodyFatPct\":", v.bodyFatPct());
        appendNamedTimedValue(sb, ",\"leanBodyMassKg\":", v.leanBodyMassKg());
        sb.append(",\"highHeartRateEvents7d\":").append(v.highHeartRateEvents7d());
        sb.append(",\"lowHeartRateEvents7d\":").append(v.lowHeartRateEvents7d());
        sb.append(",\"irregularRhythmEvents7d\":").append(v.irregularRhythmEvents7d());
        sb.append(",\"sleepApneaEvents7d\":").append(v.sleepApneaEvents7d());
        sb.append('}');
    }

    private static void appendPerformance(StringBuilder sb, HealthDashboardProjector.PerformanceSummary p) {
        sb.append('{');
        sb.append("\"runningPowerW\":");
        appendTimedValue(sb, p.runningPowerW());
        appendNamedTimedValue(sb, ",\"runningSpeedMps\":", p.runningSpeedMps());
        appendNamedTimedValue(sb, ",\"runningStrideLengthM\":", p.runningStrideLengthM());
        appendNamedTimedValue(sb, ",\"runningVerticalOscillationCm\":", p.runningVerticalOscillationCm());
        appendNamedTimedValue(sb, ",\"runningGroundContactTimeMs\":", p.runningGroundContactTimeMs());
        appendNamedTimedValue(sb, ",\"cyclingPowerW\":", p.cyclingPowerW());
        appendNamedTimedValue(sb, ",\"cyclingSpeedMps\":", p.cyclingSpeedMps());
        appendNamedTimedValue(sb, ",\"cyclingCadenceRpm\":", p.cyclingCadenceRpm());
        appendNamedTimedValue(sb, ",\"cyclingFtpW\":", p.cyclingFtpW());
        appendNamedTimedValue(sb, ",\"underwaterDepthM\":", p.underwaterDepthM());
        appendNamedTimedValue(sb, ",\"waterTemperatureC\":", p.waterTemperatureC());
        appendNamedTimedValue(sb, ",\"walkingSpeedMps\":", p.walkingSpeedMps());
        appendNamedTimedValue(sb, ",\"walkingStepLengthM\":", p.walkingStepLengthM());
        appendNamedTimedValue(sb, ",\"walkingDoubleSupportPct\":", p.walkingDoubleSupportPct());
        appendNamedTimedValue(sb, ",\"walkingAsymmetryPct\":", p.walkingAsymmetryPct());
        appendNamedTimedValue(sb, ",\"walkingSteadinessPct\":", p.walkingSteadinessPct());
        appendNamedTimedValue(sb, ",\"sixMinuteWalkDistanceM\":", p.sixMinuteWalkDistanceM());
        appendNamedTimedValue(sb, ",\"afibBurdenPct\":", p.afibBurdenPct());
        appendNamedTimedValue(sb, ",\"workoutEffortScore\":", p.workoutEffortScore());
        sb.append('}');
    }

    private static void appendSleep(StringBuilder sb, HealthSleepAggregator.SleepSessionSummary sleep, int segmentCap) {
        sb.append('{');
        sb.append("\"present\":").append(sleep.sleepPresent());
        sb.append(",\"inBedPresent\":").append(sleep.inBedPresent());
        sb.append(",\"overflow\":").append(sleep.overflow());
        if (sleep.sleepPresent()) {
            sb.append(",\"sessionStartMs\":").append(sleep.sessionStartMs());
            sb.append(",\"sessionEndMs\":").append(sleep.sessionEndMs());
            sb.append(",\"asleepMinutes\":").append(sleep.asleepMinutes());
            sb.append(",\"awakeMinutes\":").append(sleep.awakeMinutes());
            sb.append(",\"coreMinutes\":").append(sleep.coreMinutes());
            sb.append(",\"deepMinutes\":").append(sleep.deepMinutes());
            sb.append(",\"remMinutes\":").append(sleep.remMinutes());
            sb.append(",\"asleepUnspecifiedMinutes\":").append(sleep.asleepUnspecifiedMinutes());
            appendNullableInt(sb, ",\"inBedMinutes\":", sleep.inBedMinutes());
            sb.append(",\"windowMinutes\":").append(sleep.windowMinutes());
            sb.append(",\"maskedUnionMinutes\":").append(sleep.maskedUnionMinutes());
            sb.append(",\"uncoveredMinutes\":").append(sleep.uncoveredMinutes());
            sb.append(",\"overlapMinutes\":").append(sleep.overlapMinutes());
            sb.append(",\"sessionRowCount\":").append(sleep.sessionRowCount());
            sb.append(",\"totalSleepRows\":").append(sleep.totalSleepRows());
            sb.append(",\"unclassifiedSleepRows\":").append(sleep.unclassifiedSleepRows());
            sb.append(",\"sleepDayBoundaryHour\":").append(sleep.sleepDayBoundaryHour());
            sb.append(",\"wakeDateIso\":");
            appendJsonString(sb, sleep.wakeDateIso());
            sb.append(",\"boundaryStartDateIso\":");
            appendJsonString(sb, sleep.boundaryStartDateIso());
            sb.append(",\"stageRuns\":{");
            boolean first = true;
            for (Map.Entry<String, Integer> e : HealthSleepAggregator.stageRunsByName(sleep).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, e.getKey());
                sb.append(':').append(e.getValue());
            }
            sb.append("},\"segments\":[");
            List<HealthSleepAggregator.StageSegment> segs = sleep.segments();
            int start = Math.max(0, segs.size() - segmentCap);
            for (int i = start; i < segs.size(); i++) {
                if (i > start) sb.append(',');
                HealthSleepAggregator.StageSegment seg = segs.get(i);
                sb.append("{\"stage\":").append(seg.stageCode())
                        .append(",\"startMs\":").append(seg.startMs())
                        .append(",\"endMs\":").append(seg.endMs())
                        .append('}');
            }
            sb.append(']');
        }
        sb.append('}');
    }

    private static void appendEcgs(StringBuilder sb, List<HealthDashboardProjector.EcgItem> ecgs,
                                   int cap, int waveCap) {
        sb.append('[');
        int count = Math.min(ecgs.size(), cap);
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            HealthDashboardProjector.EcgItem e = ecgs.get(i);
            sb.append('{');
            sb.append("\"classificationCode\":").append(e.classificationCode());
            sb.append(",\"classificationLabel\":");
            appendJsonString(sb, e.classificationLabel());
            sb.append(",\"startMs\":").append(e.startMs());
            sb.append(",\"endMs\":").append(e.endMs());
            appendNullableDouble(sb, ",\"averageHeartRateBpm\":", e.averageHeartRateBpm());
            sb.append(",\"symptomsStatus\":").append(e.symptomsStatus());
            sb.append(",\"samplingFrequencyHz\":");
            appendDouble(sb, e.samplingFrequencyHz());
            sb.append(",\"totalVoltageSamples\":").append(e.totalVoltageSamples());
            sb.append(",\"waveformUv\":[");
            float[] wave = e.waveformPreviewUv();
            if (wave != null && wave.length > 0 && waveCap > 0) {
                int len = Math.min(wave.length, waveCap);
                for (int j = 0; j < len; j++) {
                    if (j > 0) sb.append(',');
                    int idx = len == wave.length ? j : (int) Math.round((long) j * (wave.length - 1) / (double) Math.max(1, len - 1));
                    appendDouble(sb, wave[idx]);
                }
            }
            sb.append("]}");
        }
        sb.append(']');
    }

    private static void appendWorkouts(StringBuilder sb, List<HealthDashboardProjector.WorkoutItem> workouts,
                                       int cap, int routePtCap) {
        sb.append('[');
        int count = Math.min(workouts.size(), cap);
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            HealthDashboardProjector.WorkoutItem w = workouts.get(i);
            sb.append('{');
            sb.append("\"activityType\":");
            if (w.activityType() == null) sb.append("null");
            else sb.append(w.activityType());
            sb.append(",\"activityLabel\":");
            appendJsonString(sb, w.activityLabel());
            sb.append(",\"startMs\":").append(w.startMs());
            sb.append(",\"endMs\":").append(w.endMs());
            sb.append(",\"durationSeconds\":");
            appendDouble(sb, w.durationSeconds());
            appendNullableDouble(sb, ",\"totalEnergyBurnedKcal\":", w.totalEnergyBurnedKcal());
            appendNullableDouble(sb, ",\"totalBasalEnergyBurnedKcal\":", w.totalBasalEnergyBurnedKcal());
            appendNullableDouble(sb, ",\"totalDistanceMeters\":", w.totalDistanceMeters());
            if (w.totalSwimmingStrokeCount() != null && Double.isFinite(w.totalSwimmingStrokeCount())) {
                sb.append(",\"totalSwimmingStrokeCount\":");
                appendDouble(sb, w.totalSwimmingStrokeCount());
            }
            if (w.totalFlightsClimbed() != null && Double.isFinite(w.totalFlightsClimbed())) {
                sb.append(",\"totalFlightsClimbed\":");
                appendDouble(sb, w.totalFlightsClimbed());
            }
            appendNullableDouble(sb, ",\"avgHeartRateBpm\":", w.avgHeartRateBpm());
            appendNullableDouble(sb, ",\"maxHeartRateBpm\":", w.maxHeartRateBpm());
            sb.append(",\"route\":");
            appendRoute(sb, w.route(), routePtCap);
            sb.append('}');
        }
        sb.append(']');
    }

    private static void appendRoute(StringBuilder sb, HealthDashboardProjector.WorkoutRoute r, int ptCap) {
        if (r == null || r.points().isEmpty()) {
            sb.append("null");
            return;
        }
        sb.append("{\"totalPoints\":").append(r.totalPoints());
        appendNullableDouble(sb, ",\"elevationGainMeters\":", r.elevationGainMeters());
        appendNullableDouble(sb, ",\"minAltitudeMeters\":", r.minAltitudeMeters());
        appendNullableDouble(sb, ",\"maxAltitudeMeters\":", r.maxAltitudeMeters());
        sb.append(",\"points\":[");
        List<NativeHealthLocationSeriesCodec.RoutePoint> pts = r.points();
        int n = pts.size();
        int outCount = Math.min(n, ptCap);
        for (int i = 0; i < outCount; i++) {
            if (i > 0) sb.append(',');
            int idx = outCount == n ? i : (int) Math.round((long) i * (n - 1) / (double) Math.max(1, outCount - 1));
            var pt = pts.get(idx);
            sb.append('[').append(pt.timestampMs()).append(',');
            sb.append(String.format(Locale.US, "%.6f", pt.latitude())).append(',');
            sb.append(String.format(Locale.US, "%.6f", pt.longitude()));
            if (pt.altitudeMeters() != null && Double.isFinite(pt.altitudeMeters())) {
                sb.append(',');
                appendDouble(sb, pt.altitudeMeters());
            }
            sb.append(']');
        }
        sb.append("]}");
    }

    private static void appendNamedTimedValue(StringBuilder sb, String prefix,
                                              HealthDashboardProjector.TimedValue tv) {
        sb.append(prefix);
        appendTimedValue(sb, tv);
    }

    private static void appendTimedValue(StringBuilder sb, HealthDashboardProjector.TimedValue tv) {
        if (tv == null || !Double.isFinite(tv.value())) {
            sb.append("null");
            return;
        }
        sb.append("{\"tsMs\":").append(tv.timestampMs()).append(",\"v\":");
        appendDouble(sb, tv.value());
        sb.append('}');
    }

    private static void appendNullableDouble(StringBuilder sb, String prefix, Double value) {
        sb.append(prefix);
        if (value == null || !Double.isFinite(value)) sb.append("null");
        else appendDouble(sb, value);
    }

    private static void appendNullableInt(StringBuilder sb, String prefix, Integer value) {
        sb.append(prefix);
        if (value == null) sb.append("null");
        else sb.append(value);
    }

    static void appendDouble(StringBuilder sb, double v) {
        if (!Double.isFinite(v)) { sb.append("null"); return; }
        double rounded = Math.rint(v);
        if (Math.abs(v - rounded) < 1e-6 && Math.abs(v) < 1e15) {
            sb.append((long) rounded);
        } else {
            sb.append(String.format(Locale.US, "%.3f", v).replaceAll("0+$", "").replaceAll("\\.$", ""));
        }
    }

    static void appendJsonString(StringBuilder sb, String s) {
        if (s == null) { sb.append("null"); return; }
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
