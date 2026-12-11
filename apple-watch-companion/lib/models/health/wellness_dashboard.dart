import 'package:flutter/foundation.dart';
import 'health_json.dart';

/// Timestamped HealthKit category observation (epoch millis + raw category enum value).
final class TimedCategoryPoint {
  final int timestampMs;
  final int value;

  const TimedCategoryPoint({required this.timestampMs, required this.value});

  static TimedCategoryPoint? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final ts = HealthJson.nonNegativeInt(raw['tsMs']);
    final v = HealthJson.nonNegativeInt(raw['v']);
    if (ts == null || v == null) return null;
    return TimedCategoryPoint(timestampMs: ts, value: v);
  }

  Map<String, dynamic> toJson() => {'timestampMs': timestampMs, 'value': value};

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is TimedCategoryPoint &&
          other.timestampMs == timestampMs &&
          other.value == value;

  @override
  int get hashCode => Object.hash(timestampMs, value);
}

/// One night's sleep stage totals grouped by Apple's 18:00 sleep-day boundary.
final class DailySleepPoint {
  final String wakeDateIso;
  final int asleepMinutes;
  final int deepMinutes;
  final int coreMinutes;
  final int remMinutes;
  final int awakeMinutes;

  const DailySleepPoint({
    required this.wakeDateIso,
    required this.asleepMinutes,
    required this.deepMinutes,
    required this.coreMinutes,
    required this.remMinutes,
    required this.awakeMinutes,
  });

  int get totalMinutes => asleepMinutes + awakeMinutes;

  static DailySleepPoint? fromMap(Object? raw) {
    if (raw is! Map) return null;
    final wakeDate = HealthJson.trimmedNonEmptyString(raw['wakeDateIso']);
    if (wakeDate == null) return null;
    final asleep = HealthJson.nonNegativeInt(raw['asleepMinutes']) ?? 0;
    final deep = HealthJson.nonNegativeInt(raw['deepMinutes']) ?? 0;
    final core = HealthJson.nonNegativeInt(raw['coreMinutes']) ?? 0;
    final rem = HealthJson.nonNegativeInt(raw['remMinutes']) ?? 0;
    final awake = HealthJson.nonNegativeInt(raw['awakeMinutes']) ?? 0;
    if (asleep == 0 && awake == 0) return null;
    return DailySleepPoint(
      wakeDateIso: wakeDate,
      asleepMinutes: asleep,
      deepMinutes: deep,
      coreMinutes: core,
      remMinutes: rem,
      awakeMinutes: awake,
    );
  }

  Map<String, dynamic> toJson() => {
    'wakeDateIso': wakeDateIso,
    'asleepMinutes': asleepMinutes,
    'deepMinutes': deepMinutes,
    'coreMinutes': coreMinutes,
    'remMinutes': remMinutes,
    'awakeMinutes': awakeMinutes,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is DailySleepPoint &&
          other.wakeDateIso == wakeDateIso &&
          other.asleepMinutes == asleepMinutes &&
          other.deepMinutes == deepMinutes &&
          other.coreMinutes == coreMinutes &&
          other.remMinutes == remMinutes &&
          other.awakeMinutes == awakeMinutes;

  @override
  int get hashCode => Object.hash(
    wakeDateIso,
    asleepMinutes,
    deepMinutes,
    coreMinutes,
    remMinutes,
    awakeMinutes,
  );
}

/// Observed hygiene (handwashing, toothbrushing), cycle tracking, and 7-day symptoms.
final class WellnessDashboard {
  final int handwashingEventsToday;
  final double? handwashingAvgDurationSec;
  final int toothbrushingEventsToday;
  final TimedCategoryPoint? menstrualFlowLatest;
  final int intermenstrualBleedingEvents30d;
  final TimedCategoryPoint? ovulationTestLatest;
  final TimedCategoryPoint? cervicalMucusLatest;
  final Map<String, int> recentSymptoms7d;

  const WellnessDashboard({
    this.handwashingEventsToday = 0,
    this.handwashingAvgDurationSec,
    this.toothbrushingEventsToday = 0,
    this.menstrualFlowLatest,
    this.intermenstrualBleedingEvents30d = 0,
    this.ovulationTestLatest,
    this.cervicalMucusLatest,
    this.recentSymptoms7d = const {},
  });

  bool get hasHygieneData =>
      handwashingEventsToday > 0 || toothbrushingEventsToday > 0;

  bool get hasCycleData =>
      menstrualFlowLatest != null ||
      intermenstrualBleedingEvents30d > 0 ||
      ovulationTestLatest != null ||
      cervicalMucusLatest != null;

  bool get hasAnyData =>
      hasHygieneData || hasCycleData || recentSymptoms7d.isNotEmpty;

  static WellnessDashboard fromMap(Object? raw) {
    if (raw is! Map) return const WellnessDashboard();
    final symptomsRaw = raw['recentSymptoms7d'];
    final symptoms = <String, int>{};
    if (symptomsRaw is Map) {
      for (final entry in symptomsRaw.entries) {
        if (symptoms.length >= 16) break;
        final key = HealthJson.trimmedNonEmptyString(entry.key);
        final count = HealthJson.positiveInt(entry.value);
        if (key != null && count != null) {
          symptoms[key] = count;
        }
      }
    }
    return WellnessDashboard(
      handwashingEventsToday:
          HealthJson.nonNegativeInt(raw['handwashingEventsToday']) ?? 0,
      handwashingAvgDurationSec: HealthJson.positiveDouble(
        raw['handwashingAvgDurationSec'],
      ),
      toothbrushingEventsToday:
          HealthJson.nonNegativeInt(raw['toothbrushingEventsToday']) ?? 0,
      menstrualFlowLatest: TimedCategoryPoint.fromMap(
        raw['menstrualFlowLatest'],
      ),
      intermenstrualBleedingEvents30d:
          HealthJson.nonNegativeInt(raw['intermenstrualBleedingEvents30d']) ??
          0,
      ovulationTestLatest: TimedCategoryPoint.fromMap(
        raw['ovulationTestLatest'],
      ),
      cervicalMucusLatest: TimedCategoryPoint.fromMap(
        raw['cervicalMucusLatest'],
      ),
      recentSymptoms7d: Map.unmodifiable(symptoms),
    );
  }

  Map<String, dynamic> toJson() => {
    if (handwashingEventsToday > 0)
      'handwashingEventsToday': handwashingEventsToday,
    if (handwashingAvgDurationSec != null)
      'handwashingAvgDurationSec': handwashingAvgDurationSec,
    if (toothbrushingEventsToday > 0)
      'toothbrushingEventsToday': toothbrushingEventsToday,
    if (menstrualFlowLatest != null)
      'menstrualFlowLatest': menstrualFlowLatest!.toJson(),
    if (intermenstrualBleedingEvents30d > 0)
      'intermenstrualBleedingEvents30d': intermenstrualBleedingEvents30d,
    if (ovulationTestLatest != null)
      'ovulationTestLatest': ovulationTestLatest!.toJson(),
    if (cervicalMucusLatest != null)
      'cervicalMucusLatest': cervicalMucusLatest!.toJson(),
    if (recentSymptoms7d.isNotEmpty) 'recentSymptoms7d': recentSymptoms7d,
  };

  @override
  bool operator ==(Object other) =>
      identical(this, other) ||
      other is WellnessDashboard &&
          other.handwashingEventsToday == handwashingEventsToday &&
          other.handwashingAvgDurationSec == handwashingAvgDurationSec &&
          other.toothbrushingEventsToday == toothbrushingEventsToday &&
          other.menstrualFlowLatest == menstrualFlowLatest &&
          other.intermenstrualBleedingEvents30d ==
              intermenstrualBleedingEvents30d &&
          other.ovulationTestLatest == ovulationTestLatest &&
          other.cervicalMucusLatest == cervicalMucusLatest &&
          mapEquals(other.recentSymptoms7d, recentSymptoms7d);

  @override
  int get hashCode => Object.hashAll([
    handwashingEventsToday,
    handwashingAvgDurationSec,
    toothbrushingEventsToday,
    menstrualFlowLatest,
    intermenstrualBleedingEvents30d,
    ovulationTestLatest,
    cervicalMucusLatest,
    ...recentSymptoms7d.entries.map((e) => Object.hash(e.key, e.value)),
  ]);
}
