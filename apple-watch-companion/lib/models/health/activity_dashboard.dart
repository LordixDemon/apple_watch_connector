import 'package:flutter/foundation.dart';
import 'health_json.dart';

/// One local calendar day in the trailing 7-day / 30-day activity trend.
final class DailyActivityPoint {
  final String dateIso;
  final double activeEnergyKcal;
  final double exerciseMinutes;
  final int standHours;
  final double steps;
  final double distanceMeters;

  const DailyActivityPoint({
    required this.dateIso,
    required this.activeEnergyKcal,
    required this.exerciseMinutes,
    required this.standHours,
    required this.steps,
    required this.distanceMeters,
  });

  static DailyActivityPoint? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final dateIso = HealthJson.trimmedNonEmptyString(raw['dateIso']);
    if (dateIso == null) return null;
    return DailyActivityPoint(
      dateIso: dateIso,
      activeEnergyKcal:
          HealthJson.nonNegativeDouble(raw['activeEnergyKcal']) ?? 0.0,
      exerciseMinutes:
          HealthJson.nonNegativeDouble(raw['exerciseMinutes']) ?? 0.0,
      standHours: HealthJson.nonNegativeInt(raw['standHours']) ?? 0,
      steps: HealthJson.nonNegativeDouble(raw['steps']) ?? 0.0,
      distanceMeters:
          HealthJson.nonNegativeDouble(raw['distanceMeters']) ?? 0.0,
    );
  }

  Map<String, dynamic> toJson() => {
    'dateIso': dateIso,
    'activeEnergyKcal': activeEnergyKcal,
    'exerciseMinutes': exerciseMinutes,
    'standHours': standHours,
    'steps': steps,
    'distanceMeters': distanceMeters,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is DailyActivityPoint &&
          other.dateIso == dateIso &&
          other.activeEnergyKcal == activeEnergyKcal &&
          other.exerciseMinutes == exerciseMinutes &&
          other.standHours == standHours &&
          other.steps == steps &&
          other.distanceMeters == distanceMeters;

  @override
  int get hashCode => Object.hash(
    dateIso,
    activeEnergyKcal,
    exerciseMinutes,
    standHours,
    steps,
    distanceMeters,
  );
}

/// Today's observed activity rings, cumulative totals, observed-only goals, and trend series.
final class ActivityDashboard {
  final String? dateIso;
  final double? activeEnergyKcal;
  final double? basalEnergyKcal;
  final double? exerciseMinutes;
  final double? moveTimeMinutes;
  final double? standTimeMinutes;
  final int? standHours;
  final List<int> stoodHourIndices;
  final double? steps;
  final double? distanceWalkingRunningMeters;
  final double? distanceCyclingMeters;
  final double? distanceSwimmingMeters;
  final double? swimmingStrokeCount;
  final double? pushCount;
  final double? distanceWheelchairMeters;
  final double? distanceSnowSportsMeters;
  final double? distancePaddleMeters;
  final double? distanceRowingMeters;
  final double? distanceCrossCountrySkiingMeters;
  final double? distanceSkatingMeters;
  final double? flightsClimbed;
  final double? timeInDaylightMinutes;
  final double? mindfulMinutes;
  final double? dietaryWaterMl;
  final double? dietaryEnergyKcal;
  final double? dietaryCaffeineMg;
  final double? activeEnergyGoalKcal;
  final double? exerciseGoalMinutes;
  final int? standHourGoal;
  final double? moveTimeGoalMinutes;
  final double? sleepDurationGoalMinutes;
  final bool ringsPaused;
  final List<DailyActivityPoint> sevenDayTrend;
  final List<DailyActivityPoint> thirtyDayTrend;

  const ActivityDashboard({
    this.dateIso,
    this.activeEnergyKcal,
    this.basalEnergyKcal,
    this.exerciseMinutes,
    this.moveTimeMinutes,
    this.standTimeMinutes,
    this.standHours,
    this.stoodHourIndices = const [],
    this.steps,
    this.distanceWalkingRunningMeters,
    this.distanceCyclingMeters,
    this.distanceSwimmingMeters,
    this.swimmingStrokeCount,
    this.pushCount,
    this.distanceWheelchairMeters,
    this.distanceSnowSportsMeters,
    this.distancePaddleMeters,
    this.distanceRowingMeters,
    this.distanceCrossCountrySkiingMeters,
    this.distanceSkatingMeters,
    this.flightsClimbed,
    this.timeInDaylightMinutes,
    this.mindfulMinutes,
    this.dietaryWaterMl,
    this.dietaryEnergyKcal,
    this.dietaryCaffeineMg,
    this.activeEnergyGoalKcal,
    this.exerciseGoalMinutes,
    this.standHourGoal,
    this.moveTimeGoalMinutes,
    this.sleepDurationGoalMinutes,
    this.ringsPaused = false,
    this.sevenDayTrend = const [],
    this.thirtyDayTrend = const [],
  });

  bool get hasAnyData =>
      activeEnergyKcal != null ||
      basalEnergyKcal != null ||
      exerciseMinutes != null ||
      moveTimeMinutes != null ||
      standTimeMinutes != null ||
      standHours != null ||
      steps != null ||
      distanceWalkingRunningMeters != null ||
      distanceCyclingMeters != null ||
      distanceSwimmingMeters != null ||
      swimmingStrokeCount != null ||
      pushCount != null ||
      distanceWheelchairMeters != null ||
      distanceSnowSportsMeters != null ||
      distancePaddleMeters != null ||
      distanceRowingMeters != null ||
      distanceCrossCountrySkiingMeters != null ||
      distanceSkatingMeters != null ||
      flightsClimbed != null ||
      timeInDaylightMinutes != null ||
      mindfulMinutes != null ||
      dietaryWaterMl != null ||
      dietaryEnergyKcal != null ||
      dietaryCaffeineMg != null ||
      activeEnergyGoalKcal != null ||
      exerciseGoalMinutes != null ||
      standHourGoal != null ||
      moveTimeGoalMinutes != null ||
      sleepDurationGoalMinutes != null ||
      ringsPaused ||
      sevenDayTrend.isNotEmpty ||
      thirtyDayTrend.isNotEmpty;

  static ActivityDashboard fromMap(Object? raw) {
    if (raw is! Map) return const ActivityDashboard();
    final stoodRaw = raw['stoodHourIndices'];
    final stoodHours = <int>[];
    if (stoodRaw is List) {
      for (final item in stoodRaw) {
        final h = HealthJson.nonNegativeInt(item);
        if (h != null && h < 24 && !stoodHours.contains(h)) {
          stoodHours.add(h);
        }
      }
      stoodHours.sort();
    }

    return ActivityDashboard(
      dateIso: HealthJson.optionalString(raw['dateIso']),
      activeEnergyKcal: HealthJson.nonNegativeDouble(raw['activeEnergyKcal']),
      basalEnergyKcal: HealthJson.nonNegativeDouble(raw['basalEnergyKcal']),
      exerciseMinutes: HealthJson.nonNegativeDouble(raw['exerciseMinutes']),
      moveTimeMinutes: HealthJson.nonNegativeDouble(raw['moveTimeMinutes']),
      standTimeMinutes: HealthJson.nonNegativeDouble(raw['standTimeMinutes']),
      standHours: HealthJson.nonNegativeInt(raw['standHours']),
      stoodHourIndices: List.unmodifiable(stoodHours),
      steps: HealthJson.nonNegativeDouble(raw['steps']),
      distanceWalkingRunningMeters: HealthJson.nonNegativeDouble(
        raw['distanceWalkingRunningMeters'],
      ),
      distanceCyclingMeters: HealthJson.nonNegativeDouble(
        raw['distanceCyclingMeters'],
      ),
      distanceSwimmingMeters: HealthJson.nonNegativeDouble(
        raw['distanceSwimmingMeters'],
      ),
      swimmingStrokeCount: HealthJson.nonNegativeDouble(
        raw['swimmingStrokeCount'],
      ),
      pushCount: HealthJson.nonNegativeDouble(raw['pushCount']),
      distanceWheelchairMeters: HealthJson.nonNegativeDouble(
        raw['distanceWheelchairMeters'],
      ),
      distanceSnowSportsMeters: HealthJson.nonNegativeDouble(
        raw['distanceSnowSportsMeters'],
      ),
      distancePaddleMeters: HealthJson.nonNegativeDouble(
        raw['distancePaddleMeters'],
      ),
      distanceRowingMeters: HealthJson.nonNegativeDouble(
        raw['distanceRowingMeters'],
      ),
      distanceCrossCountrySkiingMeters: HealthJson.nonNegativeDouble(
        raw['distanceCrossCountrySkiingMeters'],
      ),
      distanceSkatingMeters: HealthJson.nonNegativeDouble(
        raw['distanceSkatingMeters'],
      ),
      flightsClimbed: HealthJson.nonNegativeDouble(raw['flightsClimbed']),
      timeInDaylightMinutes: HealthJson.nonNegativeDouble(
        raw['timeInDaylightMinutes'],
      ),
      mindfulMinutes: HealthJson.nonNegativeDouble(raw['mindfulMinutes']),
      dietaryWaterMl: HealthJson.nonNegativeDouble(raw['dietaryWaterMl']),
      dietaryEnergyKcal: HealthJson.nonNegativeDouble(raw['dietaryEnergyKcal']),
      dietaryCaffeineMg: HealthJson.nonNegativeDouble(raw['dietaryCaffeineMg']),
      activeEnergyGoalKcal: HealthJson.positiveDouble(
        raw['activeEnergyGoalKcal'],
      ),
      exerciseGoalMinutes: HealthJson.positiveDouble(
        raw['exerciseGoalMinutes'],
      ),
      standHourGoal: HealthJson.positiveInt(raw['standHourGoal']),
      moveTimeGoalMinutes: HealthJson.positiveDouble(
        raw['moveTimeGoalMinutes'],
      ),
      sleepDurationGoalMinutes: HealthJson.positiveDouble(
        raw['sleepDurationGoalMinutes'],
      ),
      ringsPaused: raw['ringsPaused'] == true,
      sevenDayTrend: HealthJson.boundedList(
        raw['sevenDayTrend'],
        14,
        DailyActivityPoint.fromMap,
      ),
      thirtyDayTrend: HealthJson.boundedList(
        raw['thirtyDayTrend'],
        35,
        DailyActivityPoint.fromMap,
      ),
    );
  }

  Map<String, dynamic> toJson() => {
    if (dateIso != null) 'dateIso': dateIso,
    if (activeEnergyKcal != null) 'activeEnergyKcal': activeEnergyKcal,
    if (basalEnergyKcal != null) 'basalEnergyKcal': basalEnergyKcal,
    if (exerciseMinutes != null) 'exerciseMinutes': exerciseMinutes,
    if (moveTimeMinutes != null) 'moveTimeMinutes': moveTimeMinutes,
    if (standTimeMinutes != null) 'standTimeMinutes': standTimeMinutes,
    if (standHours != null) 'standHours': standHours,
    if (stoodHourIndices.isNotEmpty) 'stoodHourIndices': stoodHourIndices,
    if (steps != null) 'steps': steps,
    if (distanceWalkingRunningMeters != null)
      'distanceWalkingRunningMeters': distanceWalkingRunningMeters,
    if (distanceCyclingMeters != null)
      'distanceCyclingMeters': distanceCyclingMeters,
    if (distanceSwimmingMeters != null)
      'distanceSwimmingMeters': distanceSwimmingMeters,
    if (swimmingStrokeCount != null) 'swimmingStrokeCount': swimmingStrokeCount,
    if (pushCount != null) 'pushCount': pushCount,
    if (distanceWheelchairMeters != null)
      'distanceWheelchairMeters': distanceWheelchairMeters,
    if (distanceSnowSportsMeters != null)
      'distanceSnowSportsMeters': distanceSnowSportsMeters,
    if (distancePaddleMeters != null)
      'distancePaddleMeters': distancePaddleMeters,
    if (distanceRowingMeters != null)
      'distanceRowingMeters': distanceRowingMeters,
    if (distanceCrossCountrySkiingMeters != null)
      'distanceCrossCountrySkiingMeters': distanceCrossCountrySkiingMeters,
    if (distanceSkatingMeters != null)
      'distanceSkatingMeters': distanceSkatingMeters,
    if (flightsClimbed != null) 'flightsClimbed': flightsClimbed,
    if (timeInDaylightMinutes != null)
      'timeInDaylightMinutes': timeInDaylightMinutes,
    if (mindfulMinutes != null) 'mindfulMinutes': mindfulMinutes,
    if (dietaryWaterMl != null) 'dietaryWaterMl': dietaryWaterMl,
    if (dietaryEnergyKcal != null) 'dietaryEnergyKcal': dietaryEnergyKcal,
    if (dietaryCaffeineMg != null) 'dietaryCaffeineMg': dietaryCaffeineMg,
    if (activeEnergyGoalKcal != null)
      'activeEnergyGoalKcal': activeEnergyGoalKcal,
    if (exerciseGoalMinutes != null) 'exerciseGoalMinutes': exerciseGoalMinutes,
    if (standHourGoal != null) 'standHourGoal': standHourGoal,
    if (moveTimeGoalMinutes != null) 'moveTimeGoalMinutes': moveTimeGoalMinutes,
    if (sleepDurationGoalMinutes != null)
      'sleepDurationGoalMinutes': sleepDurationGoalMinutes,
    if (ringsPaused) 'ringsPaused': ringsPaused,
    if (sevenDayTrend.isNotEmpty)
      'sevenDayTrend': sevenDayTrend.map((d) => d.toJson()).toList(),
    if (thirtyDayTrend.isNotEmpty)
      'thirtyDayTrend': thirtyDayTrend.map((d) => d.toJson()).toList(),
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is ActivityDashboard &&
          other.dateIso == dateIso &&
          other.activeEnergyKcal == activeEnergyKcal &&
          other.basalEnergyKcal == basalEnergyKcal &&
          other.exerciseMinutes == exerciseMinutes &&
          other.moveTimeMinutes == moveTimeMinutes &&
          other.standTimeMinutes == standTimeMinutes &&
          other.standHours == standHours &&
          listEquals(other.stoodHourIndices, stoodHourIndices) &&
          other.steps == steps &&
          other.distanceWalkingRunningMeters == distanceWalkingRunningMeters &&
          other.distanceCyclingMeters == distanceCyclingMeters &&
          other.distanceSwimmingMeters == distanceSwimmingMeters &&
          other.swimmingStrokeCount == swimmingStrokeCount &&
          other.pushCount == pushCount &&
          other.distanceWheelchairMeters == distanceWheelchairMeters &&
          other.distanceSnowSportsMeters == distanceSnowSportsMeters &&
          other.distancePaddleMeters == distancePaddleMeters &&
          other.distanceRowingMeters == distanceRowingMeters &&
          other.distanceCrossCountrySkiingMeters ==
              distanceCrossCountrySkiingMeters &&
          other.distanceSkatingMeters == distanceSkatingMeters &&
          other.flightsClimbed == flightsClimbed &&
          other.timeInDaylightMinutes == timeInDaylightMinutes &&
          other.mindfulMinutes == mindfulMinutes &&
          other.dietaryWaterMl == dietaryWaterMl &&
          other.dietaryEnergyKcal == dietaryEnergyKcal &&
          other.dietaryCaffeineMg == dietaryCaffeineMg &&
          other.activeEnergyGoalKcal == activeEnergyGoalKcal &&
          other.exerciseGoalMinutes == exerciseGoalMinutes &&
          other.standHourGoal == standHourGoal &&
          other.moveTimeGoalMinutes == moveTimeGoalMinutes &&
          other.sleepDurationGoalMinutes == sleepDurationGoalMinutes &&
          other.ringsPaused == ringsPaused &&
          listEquals(other.sevenDayTrend, sevenDayTrend) &&
          listEquals(other.thirtyDayTrend, thirtyDayTrend);

  @override
  int get hashCode => Object.hashAll([
    dateIso,
    activeEnergyKcal,
    basalEnergyKcal,
    exerciseMinutes,
    moveTimeMinutes,
    standTimeMinutes,
    standHours,
    Object.hashAll(stoodHourIndices),
    steps,
    distanceWalkingRunningMeters,
    distanceCyclingMeters,
    distanceSwimmingMeters,
    swimmingStrokeCount,
    pushCount,
    distanceWheelchairMeters,
    distanceSnowSportsMeters,
    distancePaddleMeters,
    distanceRowingMeters,
    distanceCrossCountrySkiingMeters,
    distanceSkatingMeters,
    flightsClimbed,
    timeInDaylightMinutes,
    mindfulMinutes,
    dietaryWaterMl,
    dietaryEnergyKcal,
    dietaryCaffeineMg,
    activeEnergyGoalKcal,
    exerciseGoalMinutes,
    standHourGoal,
    moveTimeGoalMinutes,
    sleepDurationGoalMinutes,
    ringsPaused,
    Object.hashAll(sevenDayTrend),
    Object.hashAll(thirtyDayTrend),
  ]);
}
